package dev.thihup.ejb.core.cdi;

import dev.thihup.ejb.core.context.EjbSessionContext;
import dev.thihup.ejb.core.descriptor.EjbJarDescriptor;
import dev.thihup.ejb.core.descriptor.EjbJarXmlParser;
import dev.thihup.ejb.core.metadata.EjbBeanDescriptor;
import dev.thihup.ejb.core.metadata.EjbMetadataScanner;
import dev.thihup.ejb.core.metadata.SessionBeanType;
import dev.thihup.ejb.core.stateful.StatefulInstanceManager;
import dev.thihup.ejb.core.timer.EjbTimerService;
import dev.thihup.ejb.core.timer.TimerManager;
import dev.thihup.ejb.spi.AsyncExecutorProvider;
import dev.thihup.ejb.spi.DeploymentDescriptorProvider;
import dev.thihup.ejb.spi.NamingProvider;
import dev.thihup.ejb.spi.NamingReference;
import dev.thihup.ejb.spi.SecurityContextProvider;
import dev.thihup.ejb.spi.SpiLoader;
import dev.thihup.ejb.spi.TimerStoreProvider;
import dev.thihup.ejb.spi.TransactionProvider;
import jakarta.ejb.EJBContext;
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
import jakarta.enterprise.inject.spi.WithAnnotations;
import jakarta.enterprise.inject.spi.configurator.AnnotatedTypeConfigurator;
import jakarta.enterprise.util.AnnotationLiteral;
import jakarta.transaction.UserTransaction;

import javax.naming.NamingException;
import java.io.Serial;
import java.lang.annotation.Annotation;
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

    private final EjbRegistry registry = new EjbRegistry();
    private final StatefulInstanceManager statefulInstanceManager = new StatefulInstanceManager();
    private final EjbJarDescriptor extraDescriptor;
    private EjbJarDescriptor ejbJarDescriptor = EjbJarDescriptor.EMPTY;
    private TransactionProvider transactionProvider;
    private SecurityContextProvider securityContextProvider;
    private NamingProvider namingProvider;
    private AsyncExecutorProvider asyncExecutorProvider;
    private TimerStoreProvider timerStoreProvider;
    private DeploymentDescriptorProvider deploymentDescriptorProvider;
    private TimerManager timerManager;

    public EjbLiteExtension() {
        this(EjbJarDescriptor.EMPTY);
    }

    public EjbLiteExtension(EjbJarDescriptor extraDescriptor) {
        this.extraDescriptor = extraDescriptor != null ? extraDescriptor : EjbJarDescriptor.EMPTY;
    }

    public void beforeBeanDiscovery(@Observes BeforeBeanDiscovery bbd) {
        ClassLoader cl = Thread.currentThread().getContextClassLoader();
        this.transactionProvider = SpiLoader.loadHighestPriority(TransactionProvider.class, TransactionProvider::priority, cl);
        this.securityContextProvider = SpiLoader.loadHighestPriority(SecurityContextProvider.class, SecurityContextProvider::priority, cl);
        this.namingProvider = SpiLoader.loadHighestPriority(NamingProvider.class, NamingProvider::priority, cl);
        this.asyncExecutorProvider = SpiLoader.loadHighestPriority(AsyncExecutorProvider.class, AsyncExecutorProvider::priority, cl);
        this.timerStoreProvider = SpiLoader.loadHighestPriority(TimerStoreProvider.class, TimerStoreProvider::priority, cl);
        this.deploymentDescriptorProvider = SpiLoader.loadHighestPriority(
                DeploymentDescriptorProvider.class, DeploymentDescriptorProvider::priority, cl);

        EjbJarDescriptor parsed = EjbJarXmlParser.parse(deploymentDescriptorProvider.openEjbJarDescriptors(cl));
        this.ejbJarDescriptor = parsed.merge(extraDescriptor);

        bbd.addStereotype(Stateless.class, Dependent.Literal.INSTANCE);
        bbd.addStereotype(Stateful.class, Dependent.Literal.INSTANCE);
        bbd.addStereotype(Singleton.class, ApplicationScoped.Literal.INSTANCE);
    }

    public <T> void processAnnotatedType(
            @Observes @WithAnnotations({Stateless.class, Stateful.class, Singleton.class}) ProcessAnnotatedType<T> pat) {
        AnnotatedType<T> annotatedType = pat.getAnnotatedType();
        Class<T> beanClass = annotatedType.getJavaClass();
        if (beanClass.isInterface()) {
            return;
        }

        Optional<EjbBeanDescriptor> maybeDescriptor = EjbMetadataScanner.scan(beanClass, ejbJarDescriptor);
        if (maybeDescriptor.isEmpty()) {
            return;
        }

        EjbBeanDescriptor descriptor = maybeDescriptor.get();
        registry.register(descriptor);

        AnnotatedTypeConfigurator<T> configurator = pat.configureAnnotatedType();
        configurator.add(EJB_MANAGED_LITERAL);
        configurator.add(Default.Literal.INSTANCE);
        configurator.add(EjbName.Literal.of(descriptor.ejbName()));

        if (!hasExplicitCdiScope(annotatedType)) {
            if (descriptor.type() == SessionBeanType.SINGLETON) {
                configurator.add(ApplicationScoped.Literal.INSTANCE);
            } else {
                configurator.add(Dependent.Literal.INSTANCE);
            }
        }
    }

    public void afterBeanDiscovery(@Observes AfterBeanDiscovery abd, BeanManager beanManager) {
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
                timerStoreProvider, transactionProvider, beanManager, registry, ejbJarDescriptor);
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
    }

    public <X> void processInjectionTarget(@Observes ProcessInjectionTarget<X> pit, BeanManager beanManager) {
        Class<?> javaClass = pit.getAnnotatedType().getJavaClass();
        if (EjbInjectionTarget.hasEjbOrResourceMembers(javaClass)) {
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
        String moduleName = System.getProperty("dev.thihup.ejb.moduleName", "default");
        Map<String, VisitState> states = new HashMap<>();
        try {
            bindPortableJndiNames(moduleName, beanManager);
            for (EjbBeanDescriptor descriptor : registry.allDescriptors()) {
                if (descriptor.type() == SessionBeanType.SINGLETON && descriptor.startup()) {
                    initializeSingletonWithDependencies(descriptor, states, beanManager);
                }
            }
            timerManager.registerAutomaticTimers(registry.allDescriptors());
        } catch (RuntimeException | NamingException ex) {
            adv.addDeploymentProblem(new DeploymentException("Failed during EJB deployment validation", ex));
        }
    }

    private void bindPortableJndiNames(String moduleName, BeanManager beanManager) throws NamingException {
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

    private static NamingReference createViewReference(EjbBeanDescriptor descriptor,
                                                       Class<?> view,
                                                       BeanManager beanManager) {
        return () -> {
            Bean<?> bean = beanManager.resolve(beanManager.getBeans(
                    descriptor.beanClass(), EjbName.Literal.of(descriptor.ejbName())));
            Object instance = beanManager.getReference(
                    bean, descriptor.beanClass(), beanManager.createCreationalContext(bean));
            return EjbViewProxy.wrapIfInterface(view, instance);
        };
    }

    public void beforeShutdown(@Observes BeforeShutdown bs) {
        if (timerManager != null) {
            timerManager.cancelAll();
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
}
