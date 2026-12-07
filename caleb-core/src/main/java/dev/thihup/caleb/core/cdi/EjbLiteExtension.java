package dev.thihup.caleb.core.cdi;

import dev.thihup.caleb.core.context.EjbSessionContext;
import dev.thihup.caleb.core.descriptor.EjbJarDescriptor;
import dev.thihup.caleb.core.descriptor.EjbJarXmlParser;
import dev.thihup.caleb.core.metadata.EjbBeanDescriptor;
import dev.thihup.caleb.core.metadata.EjbMetadataScanner;
import dev.thihup.caleb.core.metadata.SessionBeanType;
import dev.thihup.caleb.core.stateful.StatefulInstanceManager;
import dev.thihup.caleb.core.stateless.StatelessInstanceManager;
import dev.thihup.caleb.core.timer.EjbTimerService;
import dev.thihup.caleb.core.timer.TimerManager;
import dev.thihup.caleb.spi.AsyncExecutorProvider;
import dev.thihup.caleb.spi.DeploymentDescriptorProvider;
import dev.thihup.caleb.spi.NamingProvider;
import dev.thihup.caleb.spi.NamingReference;
import dev.thihup.caleb.spi.SecurityContextProvider;
import dev.thihup.caleb.spi.SpiLoader;
import dev.thihup.caleb.spi.StatelessPoolProvider;
import dev.thihup.caleb.spi.TimerStoreProvider;
import dev.thihup.caleb.spi.TransactionProvider;
import jakarta.ejb.EJBContext;
import jakarta.ejb.EJBException;
import jakarta.ejb.SessionContext;
import jakarta.ejb.Singleton;
import jakarta.ejb.Stateful;
import jakarta.ejb.Stateless;
import jakarta.ejb.TimerService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.ConversationScoped;
import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.context.RequestScoped;
import jakarta.enterprise.context.SessionScoped;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.Default;
import jakarta.enterprise.inject.spi.AfterBeanDiscovery;
import jakarta.enterprise.inject.spi.AfterDeploymentValidation;
import jakarta.enterprise.inject.spi.AnnotatedType;
import jakarta.enterprise.inject.spi.Bean;
import jakarta.enterprise.inject.spi.BeanManager;
import jakarta.enterprise.inject.spi.BeforeBeanDiscovery;
import jakarta.enterprise.inject.spi.BeforeShutdown;
import jakarta.enterprise.inject.spi.DeploymentException;
import jakarta.enterprise.inject.spi.Extension;
import jakarta.enterprise.inject.spi.ProcessAnnotatedType;
import jakarta.enterprise.inject.spi.ProcessInjectionTarget;
import jakarta.enterprise.inject.spi.configurator.AnnotatedTypeConfigurator;
import jakarta.enterprise.util.AnnotationLiteral;
import jakarta.interceptor.AroundInvoke;
import jakarta.interceptor.AroundTimeout;
import jakarta.interceptor.Interceptors;
import jakarta.transaction.UserTransaction;

import javax.naming.NamingException;
import java.io.Serial;
import java.lang.annotation.Annotation;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * CDI {@link Extension} adapting Jakarta Enterprise Beans 4.0 Lite session beans
 * ({@code @Stateless}, {@code @Stateful}, {@code @Singleton}) into CDI beans with
 * container-managed lifecycle, concurrency, and context support.
 */
public class EjbLiteExtension implements Extension {

    private static final Annotation EJB_MANAGED_LITERAL = new EjbManagedLiteral();
    private static final Annotation CDI_SINGLETON_LITERAL = new CdiSingletonLiteral();
    private static final Map<BeforeBeanDiscovery, EjbLiteExtension> ACTIVE_BY_BBD =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
    private static final ThreadLocal<EjbJarDescriptor> PENDING_EXTRA_DESCRIPTOR = new ThreadLocal<>();

    private final EjbRegistry registry = new EjbRegistry();
    private final StatefulInstanceManager statefulInstanceManager = new StatefulInstanceManager();
    private final List<Class<?>> discoveredClasses = new ArrayList<>();
    private final EjbJarDescriptor extraDescriptor;
    private EjbJarDescriptor ejbJarDescriptor = EjbJarDescriptor.EMPTY;
    private boolean superseded;
    private TransactionProvider transactionProvider;
    private SecurityContextProvider securityContextProvider;
    private NamingProvider namingProvider;
    private AsyncExecutorProvider asyncExecutorProvider;
    private StatelessPoolProvider statelessPoolProvider;
    private StatelessInstanceManager statelessInstanceManager;
    private TimerStoreProvider timerStoreProvider;
    private DeploymentDescriptorProvider deploymentDescriptorProvider;
    private TimerManager timerManager;

    public EjbLiteExtension() {
        this(EjbJarDescriptor.EMPTY);
    }

    public EjbLiteExtension(EjbJarDescriptor extraDescriptor) {
        this.extraDescriptor = extraDescriptor != null ? extraDescriptor : EjbJarDescriptor.EMPTY;
        if (extraDescriptor != null && extraDescriptor != EjbJarDescriptor.EMPTY) {
            PENDING_EXTRA_DESCRIPTOR.set(extraDescriptor);
        }
    }

    public void beforeBeanDiscovery(@Observes BeforeBeanDiscovery bbd) {
        EjbJarDescriptor effectiveExtra = this.extraDescriptor;
        EjbJarDescriptor pending = PENDING_EXTRA_DESCRIPTOR.get();
        if (pending != null) {
            PENDING_EXTRA_DESCRIPTOR.remove();
            if (effectiveExtra == EjbJarDescriptor.EMPTY) {
                effectiveExtra = pending;
            } else if (effectiveExtra != pending) {
                effectiveExtra = effectiveExtra.merge(pending);
            }
        }
        synchronized (ACTIVE_BY_BBD) {
            EjbLiteExtension primary = ACTIVE_BY_BBD.get(bbd);
            if (primary != null && primary != this) {
                primary.mergeExtraDescriptor(effectiveExtra);
                this.superseded = true;
                return;
            }
            ACTIVE_BY_BBD.put(bbd, this);
        }
        ClassLoader cl = Thread.currentThread().getContextClassLoader();
        this.transactionProvider = SpiLoader.loadHighestPriority(TransactionProvider.class, TransactionProvider::priority, cl);
        this.securityContextProvider = SpiLoader.loadHighestPriority(SecurityContextProvider.class, SecurityContextProvider::priority, cl);
        this.namingProvider = SpiLoader.loadHighestPriority(NamingProvider.class, NamingProvider::priority, cl);
        this.asyncExecutorProvider = SpiLoader.loadHighestPriority(AsyncExecutorProvider.class, AsyncExecutorProvider::priority, cl);
        this.statelessPoolProvider = SpiLoader.loadHighestPriority(StatelessPoolProvider.class, StatelessPoolProvider::priority, cl);
        this.statelessInstanceManager = new StatelessInstanceManager(this.statelessPoolProvider);
        this.timerStoreProvider = SpiLoader.loadHighestPriority(TimerStoreProvider.class, TimerStoreProvider::priority, cl);
        this.deploymentDescriptorProvider = SpiLoader.loadHighestPriority(
                DeploymentDescriptorProvider.class, DeploymentDescriptorProvider::priority, cl);

        EjbJarDescriptor parsed = EjbJarXmlParser.parse(deploymentDescriptorProvider.openEjbJarDescriptors(cl));
        this.ejbJarDescriptor = parsed.merge(effectiveExtra);
        this.registry.setXmlDescriptor(this.ejbJarDescriptor);

        bbd.addStereotype(Stateless.class, Dependent.Literal.INSTANCE);
        bbd.addStereotype(Stateful.class, Dependent.Literal.INSTANCE);
        bbd.addStereotype(Singleton.class, ApplicationScoped.Literal.INSTANCE);
    }

    private void mergeExtraDescriptor(EjbJarDescriptor additional) {
        if (additional != null) {
            this.ejbJarDescriptor = this.ejbJarDescriptor.merge(additional);
            this.registry.setXmlDescriptor(this.ejbJarDescriptor);
        }
    }

    public <T> void processAnnotatedType(@Observes ProcessAnnotatedType<T> pat) {
        if (superseded) {
            return;
        }
        AnnotatedType<T> annotatedType = pat.getAnnotatedType();
        Class<T> beanClass = annotatedType.getJavaClass();
        if (beanClass.isInterface()
                || beanClass.isAnnotation()
                || beanClass.isEnum()
                || Modifier.isAbstract(beanClass.getModifiers())) {
            return;
        }
        discoveredClasses.add(beanClass);
        stripEjbManagedResourceAnnotations(pat, annotatedType);
        List<EjbJarDescriptor.SessionBeanXml> xmlMatches = ejbJarDescriptor.findAllSessionBeansByClass(beanClass);
        if (!beanClass.isAnnotationPresent(Stateless.class)
                && !beanClass.isAnnotationPresent(Stateful.class)
                && !beanClass.isAnnotationPresent(Singleton.class)
                && xmlMatches.isEmpty()) {
            // CDI 4.0 §3.1.4: A managed bean with @Specializes must not directly extend a session bean
            if (annotatedType.isAnnotationPresent(jakarta.enterprise.inject.Specializes.class)) {
                Class<?> superClass = beanClass.getSuperclass();
                if (superClass != null
                        && (superClass.isAnnotationPresent(Stateless.class)
                        || superClass.isAnnotationPresent(Stateful.class)
                        || superClass.isAnnotationPresent(Singleton.class))) {
                    throw new jakarta.enterprise.inject.spi.DefinitionException(
                            "Managed bean " + beanClass.getName()
                                    + " with @Specializes must not extend session bean " + superClass.getName());
                }
            }
            stripEjbInterceptorAnnotationsIfPlainClass(pat, annotatedType, beanClass);
            return;
        }

        Optional<EjbBeanDescriptor> maybeDescriptor = xmlMatches.isEmpty()
                ? EjbMetadataScanner.scan(beanClass, ejbJarDescriptor)
                : EjbMetadataScanner.scan(beanClass, ejbJarDescriptor, xmlMatches.get(0));
        if (maybeDescriptor.isEmpty()) {
            return;
        }

        EjbBeanDescriptor descriptor = maybeDescriptor.get();
        validateCdiSessionBeanRules(annotatedType, beanClass, descriptor);
        registry.register(descriptor);
        for (int i = 1; i < xmlMatches.size(); i++) {
            EjbMetadataScanner.scan(beanClass, ejbJarDescriptor, xmlMatches.get(i))
                    .ifPresent(registry::register);
        }

        AnnotatedTypeConfigurator<T> configurator = pat.configureAnnotatedType();
        configurator.remove(a -> a.annotationType() == Interceptors.class);
        configurator.constructors().forEach(c -> c.remove(a -> a.annotationType() == Interceptors.class));
        configurator.methods().forEach(m -> m.remove(
                a -> a.annotationType() == Interceptors.class
                        || a.annotationType() == AroundInvoke.class
                        || a.annotationType() == AroundTimeout.class));
        if (hasFinalNonPrivateMethod(beanClass)) {
            configurator.filterMethods(m -> {
                int mod = m.getJavaMember().getModifiers();
                return !Modifier.isFinal(mod) && !Modifier.isStatic(mod) && !Modifier.isPrivate(mod);
            }).forEach(m -> m.add(EJB_MANAGED_LITERAL));
        } else {
            configurator.add(EJB_MANAGED_LITERAL);
        }
        if (!hasExplicitQualifier(annotatedType) && !annotatedType.isAnnotationPresent(Default.class)) {
            configurator.add(Default.Literal.INSTANCE);
        }
        if (!specializesSessionBean(annotatedType, beanClass)) {
            configurator.add(EjbName.Literal.of(descriptor.ejbName()));
        }

        if (!hasExplicitCdiScope(annotatedType)) {
            if (descriptor.type() == SessionBeanType.SINGLETON) {
                if (isNormalScopeProxyable(beanClass)) {
                    configurator.add(ApplicationScoped.Literal.INSTANCE);
                } else {
                    configurator.add(CDI_SINGLETON_LITERAL);
                }
            } else if (descriptor.type() == SessionBeanType.STATELESS && isNormalScopeProxyable(beanClass)) {
                configurator.add(ApplicationScoped.Literal.INSTANCE);
            } else {
                configurator.add(Dependent.Literal.INSTANCE);
            }
        }
    }

    public void afterBeanDiscovery(@Observes AfterBeanDiscovery abd, BeanManager beanManager) {
        if (superseded) {
            return;
        }
        abd.addBean()
                .beanClass(EjbRegistry.class)
                .types(EjbRegistry.class, Object.class)
                .scope(ApplicationScoped.class)
                .createWith(ctx -> registry);

        abd.addBean()
                .beanClass(StatefulInstanceManager.class)
                .types(StatefulInstanceManager.class, Object.class)
                .scope(ApplicationScoped.class)
                .createWith(ctx -> statefulInstanceManager);

        abd.addBean()
                .beanClass(StatelessPoolProvider.class)
                .types(StatelessPoolProvider.class, Object.class)
                .scope(ApplicationScoped.class)
                .createWith(ctx -> statelessPoolProvider);

        abd.addBean()
                .beanClass(StatelessInstanceManager.class)
                .types(StatelessInstanceManager.class, Object.class)
                .scope(ApplicationScoped.class)
                .createWith(ctx -> statelessInstanceManager);

        abd.addBean()
                .beanClass(TransactionProvider.class)
                .types(TransactionProvider.class, Object.class)
                .scope(ApplicationScoped.class)
                .createWith(ctx -> transactionProvider);

        abd.addBean()
                .beanClass(NamingProvider.class)
                .types(NamingProvider.class, Object.class)
                .scope(ApplicationScoped.class)
                .createWith(ctx -> namingProvider);

        abd.addBean()
                .beanClass(AsyncExecutorProvider.class)
                .types(AsyncExecutorProvider.class, Object.class)
                .scope(ApplicationScoped.class)
                .createWith(ctx -> asyncExecutorProvider);

        abd.addBean()
                .beanClass(SecurityContextProvider.class)
                .types(SecurityContextProvider.class, Object.class)
                .scope(ApplicationScoped.class)
                .createWith(ctx -> securityContextProvider);

        SessionContext sessionContext = new EjbSessionContext(
                transactionProvider, securityContextProvider, namingProvider, beanManager);
        abd.addBean()
                .beanClass(EjbSessionContext.class)
                .types(SessionContext.class, EJBContext.class, Object.class)
                .scope(ApplicationScoped.class)
                .createWith(ctx -> sessionContext);

        abd.addBean()
                .beanClass(EjbJarDescriptor.class)
                .types(EjbJarDescriptor.class, Object.class)
                .scope(Dependent.class)
                .createWith(ctx -> ejbJarDescriptor);

        this.timerManager = new TimerManager(
                timerStoreProvider, transactionProvider, securityContextProvider, statelessInstanceManager,
                beanManager, registry, ejbJarDescriptor);
        abd.addBean()
                .beanClass(TimerManager.class)
                .types(TimerManager.class, Object.class)
                .scope(ApplicationScoped.class)
                .createWith(ctx -> timerManager);

        TimerService timerService = new EjbTimerService(timerManager);
        abd.addBean()
                .beanClass(EjbTimerService.class)
                .types(TimerService.class, Object.class)
                .scope(ApplicationScoped.class)
                .createWith(ctx -> timerService);

        try {
            namingProvider.bind("java:comp/EJBContext", sessionContext);
            namingProvider.bind("java:comp/UserTransaction", transactionProvider.getUserTransaction());
            namingProvider.bind("java:comp/TimerService", timerService);
            jakarta.transaction.TransactionSynchronizationRegistry tsr =
                    transactionProvider.getTransactionSynchronizationRegistry();
            if (tsr != null) {
                namingProvider.bind("java:comp/TransactionSynchronizationRegistry", tsr);
            }
        } catch (NamingException ex) {
            abd.addDefinitionError(new DeploymentException("Failed to bind EJB context JNDI entries", ex));
        }

        if (beanManager.getBeans(UserTransaction.class).isEmpty()) {
            abd.addBean()
                    .beanClass(UserTransaction.class)
                    .types(UserTransaction.class, Object.class)
                    .scope(ApplicationScoped.class)
                    .createWith(ctx -> transactionProvider.getUserTransaction());
        }

        abd.<Object>addObserverMethod()
                .beanClass(EjbLiteExtension.class)
                .observedType(Object.class)
                .qualifiers(jakarta.enterprise.context.BeforeDestroyed.Literal.APPLICATION)
                .notifyWith(eventContext -> destroySingletonsInReverseOrder(beanManager));
    }

    public <X> void processInjectionTarget(@Observes ProcessInjectionTarget<X> pit, BeanManager beanManager) {
        if (superseded) {
            return;
        }
        Class<?> javaClass = pit.getAnnotatedType().getJavaClass();
        if (EjbInjectionTarget.hasEjbOrResourceMembers(javaClass)
                || ejbJarDescriptor.hasInjectionTargetClass(javaClass)
                || jakarta.ejb.SessionBean.class.isAssignableFrom(javaClass)
                || registry.findByClass(javaClass).isPresent()) {
            pit.setInjectionTarget(new EjbInjectionTarget<>(
                    pit.getInjectionTarget(),
                    javaClass,
                    registry,
                    beanManager,
                    namingProvider,
                    transactionProvider
            ));
        }
    }

    public void afterDeploymentValidation(@Observes AfterDeploymentValidation adv, BeanManager beanManager) {
        if (superseded) {
            return;
        }
        String moduleName = System.getProperty("dev.thihup.caleb.moduleName", "default");
        Map<String, VisitState> states = new HashMap<>();
        try {
            bindPortableJndiNames(moduleName, beanManager);
            for (Class<?> discovered : discoveredClasses) {
                EjbInjectionTarget.bindClassLevelAnnotations(
                        discovered, registry, beanManager, namingProvider, transactionProvider);
            }
            for (EjbBeanDescriptor descriptor : registry.allDescriptors()) {
                EjbInjectionTarget.bindClassLevelAnnotations(
                        descriptor.beanClass(), registry, beanManager, namingProvider, transactionProvider);
            }
            bindEnvironmentEntriesAndRefs(beanManager);
            timerManager.registerAutomaticTimers(registry.allDescriptors());
            for (EjbBeanDescriptor descriptor : registry.allDescriptors()) {
                if (descriptor.type() == SessionBeanType.SINGLETON && descriptor.startup()) {
                    initializeSingletonWithDependencies(descriptor, states, beanManager);
                }
            }
        } catch (RuntimeException | NamingException ex) {
            adv.addDeploymentProblem(new DeploymentException("Failed during EJB deployment validation", ex));
        }
    }

    private void bindEnvironmentEntriesAndRefs(BeanManager beanManager) throws NamingException {
        ClassLoader cl = Thread.currentThread().getContextClassLoader();
        bindScopedEnvEntries(null, ejbJarDescriptor.webEnvEntries(), cl);
        bindScopedLocalRefs(null, ejbJarDescriptor.webEjbLocalRefs(), beanManager, cl);
        bindScopedResourceRefs(null, ejbJarDescriptor.webResourceRefs(), beanManager, cl);
        for (EjbJarDescriptor.SessionBeanXml sb : ejbJarDescriptor.sessionBeans()) {
            String ejbName = sb.ejbName();
            bindScopedEnvEntries(ejbName, sb.envEntries(), cl);
            bindScopedLocalRefs(ejbName, sb.ejbLocalRefs(), beanManager, cl);
            bindScopedResourceRefs(ejbName, sb.resourceRefs(), beanManager, cl);
        }
    }

    private void bindScopedEnvEntries(String ejbName,
                                      List<EjbJarDescriptor.EnvEntryXml> entries,
                                      ClassLoader cl) throws NamingException {
        for (EjbJarDescriptor.EnvEntryXml entry : entries) {
            Object boundValue = null;
            if (entry.lookupName() != null && !entry.lookupName().isBlank()) {
                String targetJndi = entry.lookupName().startsWith("java:")
                        ? entry.lookupName()
                        : "java:comp/env/" + entry.lookupName();
                NamingReference linkRef = () -> {
                    try {
                        return namingProvider.lookup(targetJndi);
                    } catch (NamingException ex) {
                        throw new EJBException("Failed lookup for env-entry '" + entry.name() + "'", ex);
                    }
                };
                boundValue = linkRef;
            } else if (entry.value() != null) {
                String effectiveType = entry.type();
                if ((effectiveType == null || effectiveType.isBlank()) && !entry.injectionTargets().isEmpty()) {
                    Class<?> inferred = resolveMemberType(entry.injectionTargets().get(0), cl);
                    if (inferred != null) {
                        effectiveType = inferred.getName();
                    }
                }
                boundValue = convertEnvValue(effectiveType, entry.value(), cl);
            }
            if (boundValue == null) {
                continue;
            }
            if (entry.name() != null && !entry.name().isBlank()) {
                String jndiName = entry.name().startsWith("java:") ? entry.name() : "java:comp/env/" + entry.name();
                namingProvider.bind(jndiName, boundValue);
                if (ejbName != null && !ejbName.isBlank()) {
                    String localRel = entry.name().startsWith("java:comp/env/")
                            ? entry.name().substring("java:comp/env/".length())
                            : (entry.name().startsWith("java:") ? null : entry.name());
                    if (localRel != null) {
                        namingProvider.bind("caleb:comp/" + ejbName + "/env/" + localRel, boundValue);
                    }
                }
            }
            for (EjbJarDescriptor.InjectionTargetXml target : entry.injectionTargets()) {
                namingProvider.bind("java:comp/env/" + target.className() + "/" + target.memberName(), boundValue);
            }
        }
    }

    private void bindScopedLocalRefs(String ejbName,
                                     List<EjbJarDescriptor.EjbLocalRefXml> refs,
                                     BeanManager beanManager,
                                     ClassLoader cl) throws NamingException {
        for (EjbJarDescriptor.EjbLocalRefXml ref : refs) {
            NamingReference namingRef = resolveLocalRef(ref, beanManager, cl);
            if (namingRef == null) {
                continue;
            }
            if (ref.name() != null && !ref.name().isBlank()) {
                String jndiName = ref.name().startsWith("java:") ? ref.name() : "java:comp/env/" + ref.name();
                namingProvider.bind(jndiName, namingRef);
                if (ejbName != null && !ejbName.isBlank()) {
                    String localRel = ref.name().startsWith("java:comp/env/")
                            ? ref.name().substring("java:comp/env/".length())
                            : (ref.name().startsWith("java:") ? null : ref.name());
                    if (localRel != null) {
                        namingProvider.bind("caleb:comp/" + ejbName + "/env/" + localRel, namingRef);
                    }
                }
            }
            for (EjbJarDescriptor.InjectionTargetXml target : ref.injectionTargets()) {
                namingProvider.bind("java:comp/env/" + target.className() + "/" + target.memberName(), namingRef);
            }
        }
    }

    private void bindScopedResourceRefs(String ejbName,
                                        List<EjbJarDescriptor.ResourceRefXml> refs,
                                        BeanManager beanManager,
                                        ClassLoader cl) throws NamingException {
        for (EjbJarDescriptor.ResourceRefXml ref : refs) {
            Object bound = resolveResourceRefValue(ref, beanManager, cl);
            if (bound == null) {
                continue;
            }
            if (ref.refName() != null && !ref.refName().isBlank()) {
                String jndiName = ref.refName().startsWith("java:")
                        ? ref.refName()
                        : "java:comp/env/" + ref.refName();
                namingProvider.bind(jndiName, bound);
                if (ejbName != null && !ejbName.isBlank()) {
                    String localRel = ref.refName().startsWith("java:comp/env/")
                            ? ref.refName().substring("java:comp/env/".length())
                            : (ref.refName().startsWith("java:") ? null : ref.refName());
                    if (localRel != null) {
                        namingProvider.bind("caleb:comp/" + ejbName + "/env/" + localRel, bound);
                    }
                }
            }
            for (EjbJarDescriptor.InjectionTargetXml target : ref.injectionTargets()) {
                namingProvider.bind("java:comp/env/" + target.className() + "/" + target.memberName(), bound);
            }
        }
    }

    private Object resolveResourceRefValue(EjbJarDescriptor.ResourceRefXml ref,
                                           BeanManager beanManager,
                                           ClassLoader cl) {
        if (ref.lookupName() != null && !ref.lookupName().isBlank()) {
            String targetJndi = ref.lookupName().startsWith("java:")
                    ? ref.lookupName()
                    : "java:comp/env/" + ref.lookupName();
            return (NamingReference) () -> {
                try {
                    return namingProvider.lookup(targetJndi);
                } catch (NamingException ex) {
                    throw new EJBException("Failed lookup for resource ref '" + ref.refName() + "'", ex);
                }
            };
        }
        String typeName = ref.refType();
        if ((typeName == null || typeName.isBlank()) && !ref.injectionTargets().isEmpty()) {
            Class<?> inferred = resolveMemberType(ref.injectionTargets().get(0), cl);
            if (inferred != null) {
                typeName = inferred.getName();
            }
        }
        if ("jakarta.ejb.SessionContext".equals(typeName) || "jakarta.ejb.EJBContext".equals(typeName)) {
            Bean<?> bean = beanManager.resolve(beanManager.getBeans(SessionContext.class));
            return beanManager.getReference(bean, SessionContext.class, beanManager.createCreationalContext(bean));
        }
        if ("jakarta.transaction.UserTransaction".equals(typeName)) {
            return transactionProvider.getUserTransaction();
        }
        if ("jakarta.ejb.TimerService".equals(typeName)) {
            Bean<?> bean = beanManager.resolve(beanManager.getBeans(TimerService.class));
            return beanManager.getReference(bean, TimerService.class, beanManager.createCreationalContext(bean));
        }
        return null;
    }

    private static Class<?> resolveMemberType(EjbJarDescriptor.InjectionTargetXml target, ClassLoader cl) {
        try {
            Class<?> owner = Class.forName(target.className(), false, cl != null ? cl : EjbLiteExtension.class.getClassLoader());
            for (Class<?> c = owner; c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (f.getName().equals(target.memberName())) {
                        return f.getType();
                    }
                }
                String setterName = "set" + Character.toUpperCase(target.memberName().charAt(0))
                        + target.memberName().substring(1);
                for (Method m : c.getDeclaredMethods()) {
                    if ((m.getName().equals(setterName) || m.getName().equals(target.memberName()))
                            && m.getParameterCount() == 1) {
                        return m.getParameterTypes()[0];
                    }
                }
            }
        } catch (ClassNotFoundException | RuntimeException ignored) {
            // Best-effort member type inference
        }
        return null;
    }

    private NamingReference resolveLocalRef(EjbJarDescriptor.EjbLocalRefXml ref,
                                            BeanManager beanManager,
                                            ClassLoader cl) {
        if (ref.lookupName() != null && !ref.lookupName().isBlank()) {
            return () -> {
                try {
                    return namingProvider.lookup(ref.lookupName());
                } catch (NamingException ex) {
                    throw new EJBException("Failed lookup for ejb-local-ref '" + ref.name() + "'", ex);
                }
            };
        }
        Class<?> viewType = null;
        if (ref.localInterface() != null && !ref.localInterface().isBlank()) {
            try {
                viewType = Class.forName(ref.localInterface(), false, cl != null ? cl : getClass().getClassLoader());
            } catch (ClassNotFoundException ignored) {
                // Ignore unresolvable interface name
            }
        }
        EjbBeanDescriptor target = null;
        if (ref.ejbLink() != null && !ref.ejbLink().isBlank()) {
            String link = ref.ejbLink();
            int hashIdx = link.indexOf('#');
            if (hashIdx >= 0) {
                link = link.substring(hashIdx + 1);
            }
            target = registry.findByName(link).orElse(null);
        } else if (viewType != null) {
            Class<?> requiredView = viewType;
            List<EjbBeanDescriptor> matches = registry.allDescriptors().stream()
                    .filter(d -> d.isValidView(requiredView))
                    .toList();
            if (matches.size() == 1) {
                target = matches.get(0);
            }
        }
        if (target == null) {
            return null;
        }
        Class<?> resolvedView = viewType != null ? viewType : target.beanClass();
        return createViewReference(target, resolvedView, beanManager);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static Object convertEnvValue(String typeName, String rawValue, ClassLoader cl) {
        if (rawValue == null) {
            return null;
        }
        if (typeName == null || typeName.isBlank() || "java.lang.String".equals(typeName)) {
            return rawValue;
        }
        String trimmed = rawValue.trim();
        return switch (typeName) {
            case "java.lang.Boolean", "boolean" -> Boolean.valueOf(trimmed);
            case "java.lang.Byte", "byte" -> Byte.valueOf(trimmed);
            case "java.lang.Short", "short" -> Short.valueOf(trimmed);
            case "java.lang.Integer", "int" -> Integer.valueOf(trimmed);
            case "java.lang.Long", "long" -> Long.valueOf(trimmed);
            case "java.lang.Float", "float" -> Float.valueOf(trimmed);
            case "java.lang.Double", "double" -> Double.valueOf(trimmed);
            case "java.lang.Character", "char" -> rawValue.isEmpty() ? '\0' : rawValue.charAt(0);
            case "java.lang.Class" -> {
                try {
                    yield Class.forName(trimmed, false, cl != null ? cl : EjbLiteExtension.class.getClassLoader());
                } catch (ClassNotFoundException ex) {
                    throw new EJBException("env-entry Class not found: " + trimmed, ex);
                }
            }
            default -> {
                try {
                    Class<?> cls = Class.forName(typeName, false, cl != null ? cl : EjbLiteExtension.class.getClassLoader());
                    if (cls.isEnum()) {
                        yield Enum.valueOf((Class<? extends Enum>) cls, trimmed);
                    }
                    yield rawValue;
                } catch (ClassNotFoundException ex) {
                    throw new EJBException("Unsupported env-entry-type: " + typeName, ex);
                }
            }
        };
    }

    private void bindPortableJndiNames(String moduleName, BeanManager beanManager) throws NamingException {
        namingProvider.bind("java:module/ModuleName", moduleName);
        namingProvider.bind("java:app/AppName", moduleName);
        for (EjbBeanDescriptor descriptor : registry.allDescriptors()) {
            List<Class<?>> views = descriptor.allClientViews();
            String ejbName = descriptor.ejbName();
            for (Class<?> view : views) {
                NamingReference reference = createViewReference(descriptor, view, beanManager);
                namingProvider.bind("java:global/" + moduleName + "/" + ejbName + "!" + view.getName(), reference);
                namingProvider.bind("java:app/" + moduleName + "/" + ejbName + "!" + view.getName(), reference);
                namingProvider.bind("java:module/" + ejbName + "!" + view.getName(), reference);
            }
            if (views.size() == 1) {
                NamingReference shortRef = createViewReference(descriptor, views.get(0), beanManager);
                namingProvider.bind("java:global/" + moduleName + "/" + ejbName, shortRef);
                namingProvider.bind("java:app/" + moduleName + "/" + ejbName, shortRef);
                namingProvider.bind("java:module/" + ejbName, shortRef);
            }
        }
    }

    private NamingReference createViewReference(EjbBeanDescriptor descriptor,
                                                Class<?> view,
                                                BeanManager beanManager) {
        return () -> {
            Object early = EjbInjectionTarget.findInConstruction(descriptor.beanClass());
            if (early != null && descriptor.type() != SessionBeanType.STATEFUL) {
                return EjbViewProxy.wrapIfInterface(descriptor, view, early);
            }
            java.util.Set<Bean<?>> beans = beanManager.getBeans(
                    descriptor.beanClass(), EjbName.Literal.of(descriptor.ejbName()));
            if (beans.isEmpty()) {
                beans = beanManager.getBeans(descriptor.beanClass(), Default.Literal.INSTANCE);
            }
            Bean<?> bean = beanManager.resolve(beans);
            Object instance = beanManager.getReference(
                    bean, descriptor.beanClass(), beanManager.createCreationalContext(bean));
            if (descriptor.type() == SessionBeanType.STATEFUL) {
                registry.bindInstanceDescriptor(instance, descriptor);
            }
            return EjbViewProxy.wrapIfInterface(descriptor, view, instance);
        };
    }

    private void destroySingletonsInReverseOrder(BeanManager beanManager) {
        List<EjbBeanDescriptor> initialized = registry.initializedSingletons();
        if (initialized.isEmpty()) {
            return;
        }
        try {
            var context = beanManager.getContext(ApplicationScoped.class);
            if (!(context instanceof jakarta.enterprise.context.spi.AlterableContext alterable)) {
                return;
            }
            for (int i = initialized.size() - 1; i >= 0; i--) {
                EjbBeanDescriptor descriptor = initialized.get(i);
                try {
                    java.util.Set<Bean<?>> beans = beanManager.getBeans(
                            descriptor.beanClass(), EjbName.Literal.of(descriptor.ejbName()));
                    if (beans.isEmpty()) {
                        beans = beanManager.getBeans(descriptor.beanClass(), Default.Literal.INSTANCE);
                    }
                    Bean<?> bean = beanManager.resolve(beans);
                    if (bean != null && bean.getScope() == ApplicationScoped.class) {
                        alterable.destroy(bean);
                    }
                } catch (RuntimeException ignored) {
                    // Best-effort reverse singleton destruction
                }
            }
        } catch (RuntimeException ignored) {
            // ApplicationScoped context may already be inactive
        }
    }

    public void beforeShutdown(@Observes BeforeShutdown bs) {
        if (superseded) {
            return;
        }
        if (timerManager != null) {
            timerManager.cancelAll();
        }
        statefulInstanceManager.shutdown();
        if (statelessPoolProvider != null) {
            statelessPoolProvider.shutdown();
        }
        if (asyncExecutorProvider != null) {
            asyncExecutorProvider.shutdown();
        }
        if (timerStoreProvider != null) {
            timerStoreProvider.shutdown();
        }
    }

    private void initializeSingletonWithDependencies(EjbBeanDescriptor descriptor,
                                                     Map<String, VisitState> states,
                                                     BeanManager beanManager) {
        String name = descriptor.ejbName();
        VisitState state = states.getOrDefault(name, VisitState.UNVISITED);
        if (state == VisitState.VISITED) {
            return;
        }
        if (state == VisitState.VISITING) {
            throw new IllegalStateException("Circular @DependsOn dependency detected involving @Singleton EJB: " + name);
        }

        states.put(name, VisitState.VISITING);
        for (String dependencyName : descriptor.dependsOn()) {
            EjbBeanDescriptor dependency = registry.findByName(dependencyName)
                    .orElseThrow(() -> new IllegalStateException(
                            "@Singleton " + name + " @DependsOn unknown EJB '" + dependencyName + "'"));
            if (dependency.type() != SessionBeanType.SINGLETON) {
                throw new IllegalStateException("@DependsOn target '" + dependencyName
                        + "' on " + name + " must be a @Singleton EJB");
            }
            initializeSingletonWithDependencies(dependency, states, beanManager);
        }

        Bean<?> bean = beanManager.resolve(beanManager.getBeans(
                descriptor.beanClass(), EjbName.Literal.of(descriptor.ejbName())));
        Object reference = beanManager.getReference(bean, descriptor.beanClass(), beanManager.createCreationalContext(bean));
        // Invoking a harmless method on the client proxy forces Weld to instantiate the @ApplicationScoped bean
        // and execute its @PostConstruct callback deterministically at startup.
        reference.toString();

        states.put(name, VisitState.VISITED);
    }

    private static boolean isNormalScopeProxyable(Class<?> beanClass) {
        if (Modifier.isFinal(beanClass.getModifiers())) {
            return false;
        }
        try {
            var ctor = beanClass.getDeclaredConstructor();
            if (Modifier.isPrivate(ctor.getModifiers())) {
                return false;
            }
        } catch (NoSuchMethodException ex) {
            return false;
        }
        return !hasFinalNonPrivateMethod(beanClass);
    }

    private static boolean hasFinalNonPrivateMethod(Class<?> beanClass) {
        for (Class<?> c = beanClass; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                int mod = m.getModifiers();
                if (Modifier.isFinal(mod) && !Modifier.isPrivate(mod) && !Modifier.isStatic(mod) && !m.isSynthetic()) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * EJB-only interceptor classes (referenced via {@code @Interceptors} or {@code ejb-jar.xml},
     * without {@code @jakarta.interceptor.Interceptor}) are instantiated and invoked directly by
     * {@code EjbInterceptorChain}. Stripping {@code @AroundInvoke}/{@code @AroundTimeout} from
     * their CDI {@link AnnotatedType} prevents CDI containers such as OpenWebBeans from trying to
     * generate self-interceptor proxies for them (which fails if the class declares {@code final} methods).
     */
    private static <T> void stripEjbInterceptorAnnotationsIfPlainClass(ProcessAnnotatedType<T> pat,
                                                                       AnnotatedType<T> annotatedType,
                                                                       Class<T> beanClass) {
        if (beanClass.isAnnotationPresent(jakarta.interceptor.Interceptor.class)) {
            return;
        }
        boolean hasAround = annotatedType.getMethods().stream()
                .anyMatch(m -> m.isAnnotationPresent(AroundInvoke.class)
                        || m.isAnnotationPresent(AroundTimeout.class));
        if (!hasAround) {
            return;
        }
        AnnotatedTypeConfigurator<T> configurator = pat.configureAnnotatedType();
        configurator.methods().forEach(m -> m.remove(
                a -> a.annotationType() == AroundInvoke.class
                        || a.annotationType() == AroundTimeout.class));
    }

    private static <T> void stripEjbManagedResourceAnnotations(ProcessAnnotatedType<T> pat, AnnotatedType<T> annotatedType) {
        boolean hasManagedResource = annotatedType.getFields().stream()
                .anyMatch(f -> f.isAnnotationPresent(jakarta.annotation.Resource.class)
                        && isEjbManagedResourceType(f.getJavaMember().getType()))
                || annotatedType.getMethods().stream()
                .anyMatch(m -> m.isAnnotationPresent(jakarta.annotation.Resource.class)
                        && m.getJavaMember().getParameterCount() == 1
                        && isEjbManagedResourceType(m.getJavaMember().getParameterTypes()[0]));
        if (!hasManagedResource) {
            return;
        }
        AnnotatedTypeConfigurator<T> configurator = pat.configureAnnotatedType();
        configurator.filterFields(f -> f.isAnnotationPresent(jakarta.annotation.Resource.class)
                        && isEjbManagedResourceType(f.getJavaMember().getType()))
                .forEach(f -> f.remove(a -> a.annotationType() == jakarta.annotation.Resource.class));
        configurator.filterMethods(m -> m.isAnnotationPresent(jakarta.annotation.Resource.class)
                        && m.getJavaMember().getParameterCount() == 1
                        && isEjbManagedResourceType(m.getJavaMember().getParameterTypes()[0]))
                .forEach(m -> m.remove(a -> a.annotationType() == jakarta.annotation.Resource.class));
    }

    private static boolean isEjbManagedResourceType(Class<?> type) {
        return type == SessionContext.class
                || type == EJBContext.class
                || type == TimerService.class
                || type == UserTransaction.class
                || type == jakarta.transaction.TransactionSynchronizationRegistry.class;
    }

    private static void validateCdiSessionBeanRules(AnnotatedType<?> annotatedType,
                                                    Class<?> beanClass,
                                                    EjbBeanDescriptor descriptor) {
        if (annotatedType.isAnnotationPresent(jakarta.decorator.Decorator.class)
                || annotatedType.isAnnotationPresent(jakarta.interceptor.Interceptor.class)) {
            throw new jakarta.enterprise.inject.spi.DefinitionException(
                    "Session bean " + beanClass.getName() + " must not be annotated @Decorator or @Interceptor");
        }
        if ((descriptor.type() == SessionBeanType.STATELESS || descriptor.type() == SessionBeanType.SINGLETON)
                && beanClass.getTypeParameters().length > 0) {
            throw new jakarta.enterprise.inject.spi.DefinitionException(
                    descriptor.type() + " session bean " + beanClass.getName() + " must not declare type parameters");
        }
        if (descriptor.type() == SessionBeanType.STATELESS) {
            if (annotatedType.isAnnotationPresent(ApplicationScoped.class)
                    || annotatedType.isAnnotationPresent(RequestScoped.class)
                    || annotatedType.isAnnotationPresent(SessionScoped.class)
                    || annotatedType.isAnnotationPresent(ConversationScoped.class)) {
                throw new jakarta.enterprise.inject.spi.DefinitionException(
                        "@Stateless session bean " + beanClass.getName() + " must be @Dependent scoped");
            }
        } else if (descriptor.type() == SessionBeanType.SINGLETON) {
            if (annotatedType.isAnnotationPresent(RequestScoped.class)
                    || annotatedType.isAnnotationPresent(SessionScoped.class)
                    || annotatedType.isAnnotationPresent(ConversationScoped.class)) {
                throw new jakarta.enterprise.inject.spi.DefinitionException(
                        "@Singleton session bean " + beanClass.getName()
                                + " must be @ApplicationScoped or @Dependent scoped");
            }
        }
        // CDI 4.0 §3.3: A producer field of a session bean must be static
        for (var field : annotatedType.getFields()) {
            if (field.isAnnotationPresent(jakarta.enterprise.inject.Produces.class)
                    && !Modifier.isStatic(field.getJavaMember().getModifiers())) {
                throw new jakarta.enterprise.inject.spi.DefinitionException(
                        "Non-static @Produces field " + field.getJavaMember().getName()
                                + " is not allowed on session bean " + beanClass.getName());
            }
        }
        // CDI 4.0 §3.2.2 & §3.4.2: Non-static producer or disposer method of a session bean must be a business method
        for (var method : annotatedType.getMethods()) {
            Method javaMethod = method.getJavaMember();
            if (method.isAnnotationPresent(jakarta.enterprise.inject.Produces.class)) {
                if (!Modifier.isStatic(javaMethod.getModifiers())
                        && !isBusinessMethodOfSessionBean(javaMethod, descriptor)) {
                    throw new jakarta.enterprise.inject.spi.DefinitionException(
                            "Non-static @Produces method " + javaMethod.getName()
                                    + " is not a business method of session bean " + beanClass.getName());
                }
            }
            boolean hasDisposes = method.getParameters().stream()
                    .anyMatch(p -> p.isAnnotationPresent(jakarta.enterprise.inject.Disposes.class));
            if (hasDisposes && !Modifier.isStatic(javaMethod.getModifiers())
                    && !isBusinessMethodOfSessionBean(javaMethod, descriptor)) {
                throw new jakarta.enterprise.inject.spi.DefinitionException(
                        "Non-static @Disposes method " + javaMethod.getName()
                                + " is not a business method of session bean " + beanClass.getName());
            }
        }
        // CDI 4.0 §3.2.4: A specializing session bean must directly extend another session bean
        // and support all local client views of the specialized session bean
        if (annotatedType.isAnnotationPresent(jakarta.enterprise.inject.Specializes.class)) {
            Class<?> superClass = beanClass.getSuperclass();
            if (superClass == null || superClass == Object.class
                    || (!superClass.isAnnotationPresent(Stateless.class)
                    && !superClass.isAnnotationPresent(Stateful.class)
                    && !superClass.isAnnotationPresent(Singleton.class))) {
                throw new jakarta.enterprise.inject.spi.DefinitionException(
                        "@Specializes session bean " + beanClass.getName()
                                + " must directly extend another session bean");
            }
            Optional<EjbBeanDescriptor> superDescriptor = EjbMetadataScanner.scan(superClass, EjbJarDescriptor.EMPTY);
            if (superDescriptor.isPresent()) {
                EjbBeanDescriptor sup = superDescriptor.get();
                for (Class<?> requiredLocal : sup.localInterfaces()) {
                    if (!descriptor.localInterfaces().contains(requiredLocal)) {
                        throw new jakarta.enterprise.inject.spi.DefinitionException(
                                "@Specializes session bean " + beanClass.getName()
                                        + " must support local business interface " + requiredLocal.getName()
                                        + " of specialized bean " + superClass.getName());
                    }
                }
                if (sup.noInterfaceView() && !descriptor.noInterfaceView()) {
                    throw new jakarta.enterprise.inject.spi.DefinitionException(
                            "@Specializes session bean " + beanClass.getName()
                                    + " must support no-interface view of specialized bean " + superClass.getName());
                }
            }
        }
    }

    private static boolean isBusinessMethodOfSessionBean(Method method, EjbBeanDescriptor descriptor) {
        if (!descriptor.localInterfaces().isEmpty() && !descriptor.noInterfaceView()) {
            for (Class<?> iface : descriptor.localInterfaces()) {
                try {
                    iface.getMethod(method.getName(), method.getParameterTypes());
                    return true;
                } catch (NoSuchMethodException ignored) {
                    // Try next local business interface
                }
            }
            return false;
        }
        int mods = method.getModifiers();
        return Modifier.isPublic(mods) && !Modifier.isFinal(mods);
    }

    private static boolean specializesSessionBean(AnnotatedType<?> annotatedType, Class<?> beanClass) {
        if (!annotatedType.isAnnotationPresent(jakarta.enterprise.inject.Specializes.class)) {
            return false;
        }
        for (Class<?> sup = beanClass.getSuperclass(); sup != null && sup != Object.class; sup = sup.getSuperclass()) {
            if (sup.isAnnotationPresent(Stateless.class)
                    || sup.isAnnotationPresent(Stateful.class)
                    || sup.isAnnotationPresent(Singleton.class)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasExplicitQualifier(AnnotatedType<?> annotatedType) {
        for (Annotation ann : annotatedType.getAnnotations()) {
            Class<? extends Annotation> type = ann.annotationType();
            if (type.isAnnotationPresent(jakarta.inject.Qualifier.class)
                    && type != jakarta.inject.Named.class
                    && type != jakarta.enterprise.inject.Any.class
                    && type != Default.class
                    && type != EjbName.class) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasExplicitCdiScope(AnnotatedType<?> annotatedType) {
        return annotatedType.isAnnotationPresent(ApplicationScoped.class)
                || annotatedType.isAnnotationPresent(RequestScoped.class)
                || annotatedType.isAnnotationPresent(SessionScoped.class)
                || annotatedType.isAnnotationPresent(ConversationScoped.class)
                || annotatedType.isAnnotationPresent(Dependent.class);
    }

    private enum VisitState {
        UNVISITED,
        VISITING,
        VISITED
    }

    private static final class EjbManagedLiteral extends AnnotationLiteral<EjbManaged> implements EjbManaged {
        @Serial
        private static final long serialVersionUID = 1L;
    }

    private static final class CdiSingletonLiteral extends AnnotationLiteral<jakarta.inject.Singleton>
            implements jakarta.inject.Singleton {
        @Serial
        private static final long serialVersionUID = 1L;
    }
}
