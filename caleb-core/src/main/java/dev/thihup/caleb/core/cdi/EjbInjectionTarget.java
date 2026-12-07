package dev.thihup.caleb.core.cdi;

import dev.thihup.caleb.core.descriptor.EjbJarDescriptor;
import dev.thihup.caleb.core.metadata.EjbBeanDescriptor;
import dev.thihup.caleb.core.metadata.SessionBeanType;
import dev.thihup.caleb.core.timer.EjbTimerService;
import dev.thihup.caleb.core.timer.TimerManager;
import dev.thihup.caleb.spi.NamingProvider;
import dev.thihup.caleb.spi.NamingReference;
import dev.thihup.caleb.spi.TransactionProvider;
import jakarta.annotation.Resource;
import jakarta.annotation.Resources;
import jakarta.ejb.EJB;
import jakarta.ejb.EJBContext;
import jakarta.ejb.EJBException;
import jakarta.ejb.EJBs;
import jakarta.ejb.SessionContext;
import jakarta.ejb.TimerService;
import jakarta.enterprise.context.spi.CreationalContext;
import jakarta.enterprise.inject.spi.Bean;
import jakarta.enterprise.inject.spi.BeanManager;
import jakarta.enterprise.inject.spi.InjectionPoint;
import jakarta.enterprise.inject.spi.InjectionTarget;
import jakarta.transaction.Status;
import jakarta.transaction.SystemException;
import jakarta.transaction.Transaction;
import jakarta.transaction.TransactionManager;
import jakarta.transaction.UserTransaction;

import javax.naming.NamingException;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * {@link InjectionTarget} decorator that performs {@link EJB}, {@link Resource}, and XML descriptor
 * field and setter injection on CDI-managed beans (both Enterprise Beans and plain CDI/Servlet clients).
 */
public class EjbInjectionTarget<X> implements InjectionTarget<X> {

    private static final Object SKIP_INJECTION = new Object();
    private static final ThreadLocal<java.util.Map<Class<?>, Object>> IN_CONSTRUCTION =
            ThreadLocal.withInitial(HashMap::new);

    private final InjectionTarget<X> delegate;
    private final Class<?> targetClass;
    private final EjbRegistry registry;
    private final BeanManager beanManager;
    private final NamingProvider namingProvider;
    private final TransactionProvider transactionProvider;
    private final List<Field> ejbFields;
    private final List<Method> ejbSetters;
    private final List<Field> resourceFields;
    private final List<Method> resourceSetters;

    public EjbInjectionTarget(InjectionTarget<X> delegate,
                              Class<?> targetClass,
                              EjbRegistry registry,
                              BeanManager beanManager,
                              NamingProvider namingProvider,
                              TransactionProvider transactionProvider) {
        this.delegate = delegate;
        this.targetClass = targetClass;
        this.registry = registry;
        this.beanManager = beanManager;
        this.namingProvider = namingProvider;
        this.transactionProvider = transactionProvider;
        this.ejbFields = findAnnotatedFields(targetClass, EJB.class);
        this.ejbSetters = findAnnotatedSetters(targetClass, EJB.class);
        this.resourceFields = findAnnotatedFields(targetClass, Resource.class);
        this.resourceSetters = findAnnotatedSetters(targetClass, Resource.class);
    }

    public static boolean hasEjbOrResourceMembers(Class<?> targetClass) {
        return !findAnnotatedFields(targetClass, EJB.class).isEmpty()
                || !findAnnotatedSetters(targetClass, EJB.class).isEmpty()
                || !findAnnotatedFields(targetClass, Resource.class).isEmpty()
                || !findAnnotatedSetters(targetClass, Resource.class).isEmpty();
    }

    /**
     * Injects {@code @EJB}, {@code @Resource}, and XML descriptor targets into an externally
     * instantiated object (such as an EJB interceptor instance).
     */
    public static <X> void injectExternal(X instance,
                                          Class<X> targetClass,
                                          EjbRegistry registry,
                                          BeanManager beanManager,
                                          NamingProvider namingProvider,
                                          TransactionProvider transactionProvider) {
        EjbInjectionTarget<X> helper = new EjbInjectionTarget<>(
                null, targetClass, registry, beanManager, namingProvider, transactionProvider);
        helper.injectEjbAndResources(instance);
    }

    private void injectEjbAndResources(X instance) {
        boolean prevInjection = dev.thihup.caleb.core.context.EjbInvocationContext.isContainerInjection();
        dev.thihup.caleb.core.context.EjbInvocationContext.setContainerInjection(true);
        try {
            for (Field field : ejbFields) {
                EJB ejb = field.getAnnotation(EJB.class);
                Object resolved = resolveEjb(ejb, field.getType(), field.getDeclaringClass(), field.getName());
                bindOptionalEjbEnv(ejb, field.getType(), field.getDeclaringClass(), field.getName());
                setField(instance, field, resolved);
            }
            for (Method setter : ejbSetters) {
                EJB ejb = setter.getAnnotation(EJB.class);
                Class<?> paramType = setter.getParameterTypes()[0];
                String propName = setterPropertyName(setter.getName());
                Object resolved = resolveEjb(ejb, paramType, setter.getDeclaringClass(), propName);
                bindOptionalEjbEnv(ejb, paramType, setter.getDeclaringClass(), propName);
                invokeSetter(instance, setter, resolved);
            }
            for (Field field : resourceFields) {
                Resource resource = field.getAnnotation(Resource.class);
                Object resolved = resolveResource(resource, field.getType(), field.getDeclaringClass(), field.getName());
                if (resolved != SKIP_INJECTION) {
                    setField(instance, field, resolved);
                }
            }
            for (Method setter : resourceSetters) {
                Resource resource = setter.getAnnotation(Resource.class);
                Object resolved = resolveResource(resource, setter.getParameterTypes()[0],
                        setter.getDeclaringClass(), setterPropertyName(setter.getName()));
                if (resolved != SKIP_INJECTION) {
                    invokeSetter(instance, setter, resolved);
                }
            }
            injectDescriptorTargets(instance);
        } finally {
            dev.thihup.caleb.core.context.EjbInvocationContext.setContainerInjection(prevInjection);
        }
    }

    @Override
    public void inject(X instance, CreationalContext<X> ctx) {
        X target = unwrapProxyInstance(instance);

        java.util.Map<Class<?>, Object> building = IN_CONSTRUCTION.get();
        boolean registeredHere = building.putIfAbsent(targetClass, target) == null;

        if (target instanceof jakarta.ejb.SessionBean sessionBean) {
            Bean<?> scBean = beanManager.resolve(beanManager.getBeans(SessionContext.class));
            SessionContext sc = (SessionContext) beanManager.getReference(
                    scBean, SessionContext.class, beanManager.createCreationalContext(scBean));
            try {
                sessionBean.setSessionContext(sc);
            } catch (java.rmi.RemoteException ex) {
                throw new EJBException("Failed to invoke SessionBean.setSessionContext", ex);
            }
        }

        boolean prevInjection = dev.thihup.caleb.core.context.EjbInvocationContext.isContainerInjection();
        dev.thihup.caleb.core.context.EjbInvocationContext.setContainerInjection(true);
        try {
            for (Field field : ejbFields) {
                EJB ejb = field.getAnnotation(EJB.class);
                Object resolved = resolveEjb(ejb, field.getType(), field.getDeclaringClass(), field.getName());
                bindOptionalEjbEnv(ejb, field.getType(), field.getDeclaringClass(), field.getName());
                setField(target, field, resolved);
            }
            for (Method setter : ejbSetters) {
                EJB ejb = setter.getAnnotation(EJB.class);
                Class<?> paramType = setter.getParameterTypes()[0];
                String propName = setterPropertyName(setter.getName());
                Object resolved = resolveEjb(ejb, paramType, setter.getDeclaringClass(), propName);
                bindOptionalEjbEnv(ejb, paramType, setter.getDeclaringClass(), propName);
                invokeSetter(target, setter, resolved);
            }
            for (Field field : resourceFields) {
                Resource resource = field.getAnnotation(Resource.class);
                Object resolved = resolveResource(resource, field.getType(), field.getDeclaringClass(), field.getName());
                if (resolved != SKIP_INJECTION) {
                    setField(target, field, resolved);
                }
            }
            for (Method setter : resourceSetters) {
                Resource resource = setter.getAnnotation(Resource.class);
                Object resolved = resolveResource(resource, setter.getParameterTypes()[0],
                        setter.getDeclaringClass(), setterPropertyName(setter.getName()));
                if (resolved != SKIP_INJECTION) {
                    invokeSetter(target, setter, resolved);
                }
            }
            injectDescriptorTargets(target);
        } catch (RuntimeException | Error ex) {
            if (registeredHere) {
                building.remove(targetClass);
                if (building.isEmpty()) {
                    IN_CONSTRUCTION.remove();
                }
            }
            throw ex;
        } finally {
            dev.thihup.caleb.core.context.EjbInvocationContext.setContainerInjection(prevInjection);
        }

        // Per CDI 4.0 §5.5.2, @Inject fields and initializer methods run after EE resource/@EJB injection
        try {
            delegate.inject(instance, ctx);
        } catch (RuntimeException | Error ex) {
            if (registeredHere) {
                building.remove(targetClass);
                if (building.isEmpty()) {
                    IN_CONSTRUCTION.remove();
                }
            }
            throw ex;
        }
    }

    /**
     * Unwraps CDI container interceptor proxies (such as OpenWebBeans {@code OwbInterceptorProxy})
     * so field/setter injection and lifecycle callbacks operate on the real bean instance.
     */
    @SuppressWarnings("unchecked")
    private static <T> T unwrapProxyInstance(T instance) {
        if (instance == null) {
            return null;
        }
        try {
            Field proxiedField = instance.getClass().getDeclaredField("owbIntDecProxiedInstance");
            proxiedField.setAccessible(true);
            Object unwrapped = proxiedField.get(instance);
            if (unwrapped != null) {
                return (T) unwrapped;
            }
        } catch (NoSuchFieldException ignored) {
            // Not an OpenWebBeans interceptor proxy
        } catch (IllegalAccessException ignored) {
            // Fall back to original instance
        }
        return instance;
    }

    @Override
    public void postConstruct(X instance) {
        Object target = unwrapProxyInstance(instance);
        EjbBeanDescriptor descriptor = registry.findByClass(targetClass).orElse(null);
        if (descriptor == null) {
            try {
                delegate.postConstruct(instance);
            } finally {
                clearInConstruction(targetClass, target);
            }
            return;
        }
        Transaction suspended = suspendActiveTx();
        if (descriptor.type() == SessionBeanType.SINGLETON && !descriptor.dependsOn().isEmpty()) {
            initializeSingletonDependencies(descriptor, new HashSet<>());
        }
        boolean startedTx = beginLifecycleTxIfNeeded(descriptor, jakarta.annotation.PostConstruct.class);
        dev.thihup.caleb.core.context.EjbInvocationContext.push(new dev.thihup.caleb.core.context.EjbInvocationContext.Frame(
                descriptor, target, null, false, null, new HashMap<>(), null, false, true));
        try {
            dev.thihup.caleb.core.interceptor.EjbInterceptorChain.invokeLifecycle(
                    descriptor, target, jakarta.annotation.PostConstruct.class,
                    registry.xmlDescriptor(), beanManager, () -> delegate.postConstruct(instance));
            if (startedTx) {
                completeLifecycleTx();
            }
            if (descriptor.type() == SessionBeanType.SINGLETON) {
                registry.recordSingletonInitialized(descriptor);
            }
        } catch (Throwable t) {
            if (startedTx) {
                rollbackLifecycleTxQuietly();
            }
            if (t instanceof RuntimeException re) {
                throw re;
            }
            if (t instanceof Error err) {
                throw err;
            }
            throw new EJBException("Lifecycle @PostConstruct failed for " + descriptor.ejbName(), new RuntimeException(t));
        } finally {
            dev.thihup.caleb.core.context.EjbInvocationContext.pop();
            resumeTx(suspended);
            clearInConstruction(targetClass, target);
        }
    }

    public static Object findInConstruction(Class<?> beanClass) {
        return IN_CONSTRUCTION.get().get(beanClass);
    }

    private static void clearInConstruction(Class<?> targetClass, Object instance) {
        java.util.Map<Class<?>, Object> building = IN_CONSTRUCTION.get();
        if (building.get(targetClass) == instance) {
            building.remove(targetClass);
        }
        if (building.isEmpty()) {
            IN_CONSTRUCTION.remove();
        }
    }

    @Override
    public void preDestroy(X instance) {
        Object target = unwrapProxyInstance(instance);
        if (dev.thihup.caleb.core.stateless.StatelessInstanceManager.consumeSkipPreDestroy(instance)
                || dev.thihup.caleb.core.stateless.StatelessInstanceManager.consumeSkipPreDestroy(target)) {
            return;
        }
        EjbBeanDescriptor descriptor = registry.findByClass(targetClass).orElse(null);
        if (descriptor == null) {
            delegate.preDestroy(instance);
            return;
        }
        Transaction suspended = suspendActiveTx();
        if (descriptor.type() == SessionBeanType.SINGLETON && !descriptor.dependsOn().isEmpty()) {
            initializeSingletonDependencies(descriptor, new HashSet<>());
        }
        boolean startedTx = beginLifecycleTxIfNeeded(descriptor, jakarta.annotation.PreDestroy.class);
        dev.thihup.caleb.core.context.EjbInvocationContext.push(new dev.thihup.caleb.core.context.EjbInvocationContext.Frame(
                descriptor, target, null, false, null, new HashMap<>(), null, false, true));
        try {
            dev.thihup.caleb.core.interceptor.EjbInterceptorChain.invokeLifecycle(
                    descriptor, target, jakarta.annotation.PreDestroy.class,
                    registry.xmlDescriptor(), beanManager, () -> delegate.preDestroy(instance));
            if (startedTx) {
                completeLifecycleTx();
            }
        } catch (Throwable t) {
            if (startedTx) {
                rollbackLifecycleTxQuietly();
            }
            if (t instanceof RuntimeException re) {
                throw re;
            }
            if (t instanceof Error err) {
                throw err;
            }
            throw new EJBException("Lifecycle @PreDestroy failed for " + descriptor.ejbName(), new RuntimeException(t));
        } finally {
            dev.thihup.caleb.core.context.EjbInvocationContext.pop();
            resumeTx(suspended);
        }
    }

    private boolean beginLifecycleTxIfNeeded(EjbBeanDescriptor descriptor,
                                             Class<? extends java.lang.annotation.Annotation> lifecycleAnn) {
        if (transactionProvider == null
                || descriptor.transactionManagement() != jakarta.ejb.TransactionManagementType.CONTAINER) {
            return false;
        }
        if (descriptor.type() != SessionBeanType.SINGLETON && descriptor.type() != SessionBeanType.STATEFUL) {
            return false;
        }
        jakarta.ejb.TransactionAttributeType effectiveAttr = null;
        for (Class<?> c = descriptor.beanClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (m.isAnnotationPresent(lifecycleAnn)) {
                    jakarta.ejb.TransactionAttribute ta = m.getAnnotation(jakarta.ejb.TransactionAttribute.class);
                    if (ta != null) {
                        effectiveAttr = ta.value();
                        break;
                    }
                    if (descriptor.xmlTransactions() != null) {
                        for (EjbJarDescriptor.ContainerTransactionXml xmlTx : descriptor.xmlTransactions()) {
                            if (xmlTx.method().matches(m) && !"*".equals(xmlTx.method().methodName())) {
                                effectiveAttr = xmlTx.attribute();
                                break;
                            }
                        }
                    }
                }
            }
            if (effectiveAttr != null) {
                break;
            }
        }
        boolean shouldStart;
        if (effectiveAttr != null) {
            shouldStart = effectiveAttr == jakarta.ejb.TransactionAttributeType.REQUIRED
                    || effectiveAttr == jakarta.ejb.TransactionAttributeType.REQUIRES_NEW;
        } else if (descriptor.type() == SessionBeanType.SINGLETON) {
            shouldStart = descriptor.defaultTransactionAttribute() != jakarta.ejb.TransactionAttributeType.NOT_SUPPORTED;
        } else {
            shouldStart = false;
        }
        if (!shouldStart) {
            return false;
        }
        try {
            TransactionManager tm = transactionProvider.getTransactionManager();
            if (tm != null && tm.getStatus() == Status.STATUS_NO_TRANSACTION) {
                tm.begin();
                return true;
            }
            return false;
        } catch (Exception ex) {
            throw new EJBException("Failed to begin lifecycle transaction for " + descriptor.ejbName(), ex);
        }
    }

    private void completeLifecycleTx() {
        if (transactionProvider == null) {
            return;
        }
        try {
            TransactionManager tm = transactionProvider.getTransactionManager();
            if (tm == null) {
                return;
            }
            int status = tm.getStatus();
            if (status == Status.STATUS_MARKED_ROLLBACK) {
                tm.rollback();
            } else if (status == Status.STATUS_ACTIVE) {
                tm.commit();
            }
        } catch (Exception ex) {
            rollbackLifecycleTxQuietly();
            throw new EJBException("Failed to complete lifecycle transaction", ex);
        }
    }

    private void rollbackLifecycleTxQuietly() {
        if (transactionProvider == null) {
            return;
        }
        try {
            TransactionManager tm = transactionProvider.getTransactionManager();
            if (tm != null && tm.getStatus() != Status.STATUS_NO_TRANSACTION) {
                tm.rollback();
            }
        } catch (Exception ignored) {
            // Suppress secondary rollback failure
        }
    }

    private void initializeSingletonDependencies(EjbBeanDescriptor descriptor, Set<String> visited) {
        if (!visited.add(descriptor.ejbName())) {
            return;
        }
        for (String depName : descriptor.dependsOn()) {
            EjbBeanDescriptor dep = registry.findByName(depName).orElse(null);
            if (dep == null || dep.type() != SessionBeanType.SINGLETON) {
                continue;
            }
            initializeSingletonDependencies(dep, visited);
            Bean<?> depBean = beanManager.resolve(beanManager.getBeans(
                    dep.beanClass(), EjbName.Literal.of(dep.ejbName())));
            if (depBean != null) {
                Object ref = beanManager.getReference(
                        depBean, dep.beanClass(), beanManager.createCreationalContext(depBean));
                ref.toString();
            }
        }
    }

    private Transaction suspendActiveTx() {
        if (transactionProvider == null) {
            return null;
        }
        try {
            TransactionManager tm = transactionProvider.getTransactionManager();
            if (tm != null && tm.getStatus() != Status.STATUS_NO_TRANSACTION) {
                return tm.suspend();
            }
            return null;
        } catch (SystemException ex) {
            throw new EJBException("Failed to suspend transaction before EJB lifecycle callback", ex);
        }
    }

    private void resumeTx(Transaction tx) {
        if (tx == null || transactionProvider == null) {
            return;
        }
        try {
            TransactionManager tm = transactionProvider.getTransactionManager();
            if (tm != null) {
                tm.resume(tx);
            }
        } catch (Exception ex) {
            throw new EJBException("Failed to resume transaction after EJB lifecycle callback", ex);
        }
    }

    @Override
    public X produce(CreationalContext<X> ctx) {
        EjbBeanDescriptor descriptor = registry.findByClass(targetClass).orElse(null);
        if (descriptor == null) {
            return delegate.produce(ctx);
        }
        return dev.thihup.caleb.core.interceptor.EjbInterceptorChain.invokeAroundConstruct(
                descriptor, registry.xmlDescriptor(), beanManager, () -> delegate.produce(ctx));
    }

    @Override
    public void dispose(X instance) {
        delegate.dispose(instance);
    }

    @Override
    public Set<InjectionPoint> getInjectionPoints() {
        return delegate.getInjectionPoints();
    }

    private Object resolveEjb(EJB ejb, Class<?> memberType, Class<?> declaringClass, String defaultName) {
        Class<?> viewType = ejb.beanInterface() != Object.class ? ejb.beanInterface() : memberType;
        if (!ejb.name().isBlank()) {
            Object bound = tryLookupEnv("java:comp/env/" + ejb.name(), viewType);
            if (bound != null) {
                return bound;
            }
        }
        Object boundTarget = tryLookupEnv("java:comp/env/" + declaringClass.getName() + "/" + defaultName, viewType);
        if (boundTarget != null) {
            return boundTarget;
        }

        if (!ejb.lookup().isBlank()) {
            String lookupName = ejb.lookup();
            try {
                Object lookedUp = lookupName.startsWith("java:")
                        ? namingProvider.lookup(lookupName)
                        : namingProvider.lookup("java:comp/env/" + lookupName);
                if (memberType != Object.class && !memberType.isInstance(lookedUp)) {
                    throw new EJBException("JNDI object at '" + lookupName + "' is not assignable to " + memberType.getName());
                }
                return lookedUp;
            } catch (NamingException ex) {
                throw new EJBException("Failed @EJB lookup for '" + lookupName + "'", ex);
            }
        }

        EjbBeanDescriptor targetDescriptor;

        if (!ejb.beanName().isBlank()) {
            targetDescriptor = registry.findByName(ejb.beanName())
                    .orElseThrow(() -> new EJBException("No EJB registered with beanName='" + ejb.beanName() + "'"));
            if (viewType == Object.class && targetDescriptor.allClientViews().size() == 1) {
                viewType = targetDescriptor.allClientViews().get(0);
            }
            if (!targetDescriptor.isValidView(viewType)) {
                throw new EJBException("EJB '" + ejb.beanName() + "' does not expose business view " + viewType.getName());
            }
        } else {
            Class<?> requiredView = viewType;
            List<EjbBeanDescriptor> matches = registry.allDescriptors().stream()
                    .filter(d -> d.isValidView(requiredView))
                    .toList();
            if (matches.isEmpty()) {
                throw new EJBException("No EJB found matching view " + viewType.getName());
            }
            if (matches.size() > 1) {
                throw new EJBException("Ambiguous @EJB injection for view " + viewType.getName()
                        + " (" + matches.size() + " candidates); specify beanName");
            }
            targetDescriptor = matches.get(0);
        }

        Object early = IN_CONSTRUCTION.get().get(targetDescriptor.beanClass());
        if (early != null && targetDescriptor.type() != SessionBeanType.STATEFUL) {
            return EjbViewProxy.wrapIfInterface(targetDescriptor, viewType, early);
        }
        Set<Bean<?>> beans = beanManager.getBeans(
                targetDescriptor.beanClass(), EjbName.Literal.of(targetDescriptor.ejbName()));
        if (beans.isEmpty()) {
            beans = beanManager.getBeans(targetDescriptor.beanClass(), jakarta.enterprise.inject.Default.Literal.INSTANCE);
        }
        Bean<?> bean = beanManager.resolve(beans);
        Object reference = beanManager.getReference(
                bean, targetDescriptor.beanClass(), beanManager.createCreationalContext(bean));
        if (targetDescriptor.type() == SessionBeanType.STATEFUL) {
            registry.bindInstanceDescriptor(reference, targetDescriptor);
        }
        return EjbViewProxy.wrapIfInterface(targetDescriptor, viewType, reference);
    }

    private Object tryLookupEnv(String name, Class<?> expectedType) {
        try {
            Object obj = namingProvider.lookup(name);
            if (expectedType == Object.class || expectedType.isInstance(obj)) {
                return obj;
            }
        } catch (NamingException ignored) {
            // Fall back to metadata resolution
        }
        return null;
    }

    private Object resolveResource(Resource resource, Class<?> memberType, Class<?> declaringClass, String defaultName) {
        Object builtIn = null;
        if (SessionContext.class.isAssignableFrom(memberType) || memberType == EJBContext.class) {
            Bean<?> bean = beanManager.resolve(beanManager.getBeans(SessionContext.class));
            builtIn = beanManager.getReference(bean, SessionContext.class, beanManager.createCreationalContext(bean));
        } else if (memberType == UserTransaction.class) {
            builtIn = transactionProvider.getUserTransaction();
        } else if (memberType == jakarta.transaction.TransactionSynchronizationRegistry.class) {
            builtIn = transactionProvider.getTransactionSynchronizationRegistry();
        } else if (memberType == TimerService.class) {
            EjbBeanDescriptor ownerDescriptor = registry.findByClass(targetClass).orElse(null);
            if (ownerDescriptor != null) {
                Bean<?> tmBean = beanManager.resolve(beanManager.getBeans(TimerManager.class));
                TimerManager timerManager = (TimerManager) beanManager.getReference(
                        tmBean, TimerManager.class, beanManager.createCreationalContext(tmBean));
                builtIn = new EjbTimerService(timerManager, ownerDescriptor);
            } else {
                Bean<?> tsBean = beanManager.resolve(beanManager.getBeans(TimerService.class));
                builtIn = beanManager.getReference(tsBean, TimerService.class, beanManager.createCreationalContext(tsBean));
            }
        }
        if (builtIn != null) {
            bindOptionalResourceEnv(resource, declaringClass, defaultName, builtIn);
            return builtIn;
        }
        String jndiName;
        if (!resource.lookup().isBlank()) {
            jndiName = resource.lookup();
        } else if (!resource.name().isBlank()) {
            jndiName = resource.name().startsWith("java:") ? resource.name() : "java:comp/env/" + resource.name();
        } else {
            jndiName = "java:comp/env/" + declaringClass.getName() + "/" + defaultName;
        }
        try {
            return namingProvider.lookup(jndiName);
        } catch (NamingException ex) {
            if (isEnvEntryType(memberType)) {
                return SKIP_INJECTION;
            }
            throw new EJBException("Failed @Resource lookup for '" + jndiName + "'", ex);
        }
    }

    private static boolean isEnvEntryType(Class<?> type) {
        return type == String.class
                || type.isPrimitive()
                || type == Boolean.class
                || type == Byte.class
                || type == Short.class
                || type == Integer.class
                || type == Long.class
                || type == Float.class
                || type == Double.class
                || type == Character.class
                || type == Class.class
                || type.isEnum();
    }

    private void injectDescriptorTargets(X instance) {
        EjbJarDescriptor xml = registry.xmlDescriptor();
        if (xml == null) {
            return;
        }
        Set<String> hierarchy = new HashSet<>();
        for (Class<?> c = targetClass; c != null && c != Object.class; c = c.getSuperclass()) {
            hierarchy.add(c.getName());
        }
        injectEnvEntries(instance, hierarchy, xml.webEnvEntries());
        injectEjbLocalRefs(instance, hierarchy, xml.webEjbLocalRefs());
        injectResourceRefs(instance, hierarchy, xml.webResourceRefs());
        for (EjbJarDescriptor.SessionBeanXml sb : xml.sessionBeans()) {
            injectEnvEntries(instance, hierarchy, sb.envEntries());
            injectEjbLocalRefs(instance, hierarchy, sb.ejbLocalRefs());
            injectResourceRefs(instance, hierarchy, sb.resourceRefs());
        }
    }

    private void injectEnvEntries(X instance, Set<String> hierarchy, List<EjbJarDescriptor.EnvEntryXml> entries) {
        for (EjbJarDescriptor.EnvEntryXml entry : entries) {
            for (EjbJarDescriptor.InjectionTargetXml target : entry.injectionTargets()) {
                if (!hierarchy.contains(target.className())) {
                    continue;
                }
                Object value = tryLookupEncOrNull("java:comp/env/" + target.className() + "/" + target.memberName());
                if (value == null && entry.name() != null && !entry.name().isBlank()) {
                    String name = entry.name().startsWith("java:") ? entry.name() : "java:comp/env/" + entry.name();
                    value = tryLookupEncOrNull(name);
                }
                if (value != null) {
                    injectMemberValue(instance, target, value);
                }
            }
        }
    }

    private void injectEjbLocalRefs(X instance, Set<String> hierarchy, List<EjbJarDescriptor.EjbLocalRefXml> refs) {
        for (EjbJarDescriptor.EjbLocalRefXml ref : refs) {
            for (EjbJarDescriptor.InjectionTargetXml target : ref.injectionTargets()) {
                if (!hierarchy.contains(target.className())) {
                    continue;
                }
                Object value = tryLookupEncOrNull("java:comp/env/" + target.className() + "/" + target.memberName());
                if (value == null && ref.name() != null && !ref.name().isBlank()) {
                    String name = ref.name().startsWith("java:") ? ref.name() : "java:comp/env/" + ref.name();
                    value = tryLookupEncOrNull(name);
                }
                if (value != null) {
                    injectMemberValue(instance, target, value);
                }
            }
        }
    }

    private void injectResourceRefs(X instance, Set<String> hierarchy, List<EjbJarDescriptor.ResourceRefXml> refs) {
        for (EjbJarDescriptor.ResourceRefXml ref : refs) {
            for (EjbJarDescriptor.InjectionTargetXml target : ref.injectionTargets()) {
                if (!hierarchy.contains(target.className())) {
                    continue;
                }
                Class<?> memberType = findTargetMemberType(target);
                Object value = null;
                if (memberType != null && (SessionContext.class.isAssignableFrom(memberType) || memberType == EJBContext.class)) {
                    Bean<?> bean = beanManager.resolve(beanManager.getBeans(SessionContext.class));
                    value = beanManager.getReference(bean, SessionContext.class, beanManager.createCreationalContext(bean));
                } else if (memberType == UserTransaction.class) {
                    value = transactionProvider.getUserTransaction();
                } else if (memberType == jakarta.transaction.TransactionSynchronizationRegistry.class) {
                    value = transactionProvider.getTransactionSynchronizationRegistry();
                } else if (memberType == TimerService.class) {
                    value = resolveTimerServiceForOwner();
                }
                if (value == null) {
                    value = tryLookupEncOrNull("java:comp/env/" + target.className() + "/" + target.memberName());
                }
                if (value == null && ref.refName() != null && !ref.refName().isBlank()) {
                    String name = ref.refName().startsWith("java:") ? ref.refName() : "java:comp/env/" + ref.refName();
                    value = tryLookupEncOrNull(name);
                }
                if (value != null) {
                    injectMemberValue(instance, target, value);
                }
            }
        }
    }

    private Object resolveTimerServiceForOwner() {
        EjbBeanDescriptor ownerDescriptor = registry.findByClass(targetClass).orElse(null);
        if (ownerDescriptor != null) {
            Bean<?> tmBean = beanManager.resolve(beanManager.getBeans(TimerManager.class));
            TimerManager timerManager = (TimerManager) beanManager.getReference(
                    tmBean, TimerManager.class, beanManager.createCreationalContext(tmBean));
            return new EjbTimerService(timerManager, ownerDescriptor);
        }
        Bean<?> tsBean = beanManager.resolve(beanManager.getBeans(TimerService.class));
        return beanManager.getReference(tsBean, TimerService.class, beanManager.createCreationalContext(tsBean));
    }

    private Object tryLookupEncOrNull(String name) {
        try {
            return namingProvider.lookup(name);
        } catch (NamingException ignored) {
            return null;
        }
    }

    private Class<?> findTargetMemberType(EjbJarDescriptor.InjectionTargetXml target) {
        for (Class<?> c = targetClass; c != null && c != Object.class; c = c.getSuperclass()) {
            if (!c.getName().equals(target.className())) {
                continue;
            }
            Field field = findDeclaredField(c, target.memberName());
            if (field != null) {
                return field.getType();
            }
            Method setter = findDeclaredSetter(c, target.memberName());
            if (setter != null) {
                return setter.getParameterTypes()[0];
            }
        }
        return null;
    }

    private void injectMemberValue(X instance, EjbJarDescriptor.InjectionTargetXml target, Object value) {
        for (Class<?> c = targetClass; c != null && c != Object.class; c = c.getSuperclass()) {
            if (!c.getName().equals(target.className())) {
                continue;
            }
            Field field = findDeclaredField(c, target.memberName());
            if (field != null) {
                setField(instance, field, value);
                return;
            }
            Method setter = findDeclaredSetter(c, target.memberName());
            if (setter != null) {
                invokeSetter(instance, setter, value);
                return;
            }
        }
    }

    private static Field findDeclaredField(Class<?> cls, String name) {
        for (Field f : cls.getDeclaredFields()) {
            if (f.getName().equals(name)) {
                return f;
            }
        }
        return null;
    }

    private static Method findDeclaredSetter(Class<?> cls, String memberName) {
        String capitalized = memberName.isEmpty() ? memberName
                : "set" + Character.toUpperCase(memberName.charAt(0)) + memberName.substring(1);
        for (Method m : cls.getDeclaredMethods()) {
            if (m.getParameterCount() == 1
                    && (m.getName().equals(capitalized) || m.getName().equals(memberName))) {
                return m;
            }
        }
        return null;
    }

    private void bindOptionalResourceEnv(Resource resource, Class<?> declaringClass, String defaultName, Object value) {
        try {
            if (!resource.name().isBlank()) {
                String explicitName = resource.name().startsWith("java:")
                        ? resource.name()
                        : "java:comp/env/" + resource.name();
                namingProvider.bind(explicitName, value);
            }
            namingProvider.bind("java:comp/env/" + declaringClass.getName() + "/" + defaultName, value);
        } catch (NamingException ignored) {
            // Best-effort ENC registration
        }
    }

    private void bindOptionalEjbEnv(EJB ejb, Class<?> memberType, Class<?> declaringClass, String defaultName) {
        String ejbRefName = ejb.name();
        if (ejbRefName == null || ejbRefName.isBlank()) {
            return;
        }
        String name = ejbRefName.startsWith("java:") ? ejbRefName : "java:comp/env/" + ejbRefName;
        if (tryLookupEncOrNull(name) != null) {
            return;
        }
        try {
            NamingReference ref = () -> resolveEjb(ejb, memberType, declaringClass, defaultName);
            namingProvider.bind(name, ref);
        } catch (NamingException ignored) {
            // Best-effort ENC registration
        }
    }

    /**
     * Binds class-level {@code @EJB/@EJBs} and {@code @Resource/@Resources} declarations
     * from {@code targetClass} and its superclasses into JNDI ENC ({@code java:comp/env/...}).
     */
    public static void bindClassLevelAnnotations(Class<?> targetClass,
                                                 EjbRegistry registry,
                                                 BeanManager beanManager,
                                                 NamingProvider namingProvider,
                                                 TransactionProvider transactionProvider) throws NamingException {
        for (Class<?> c = targetClass; c != null && c != Object.class; c = c.getSuperclass()) {
            EJB singleEjb = c.getAnnotation(EJB.class);
            if (singleEjb != null) {
                bindClassLevelEjb(singleEjb, null, registry, beanManager, namingProvider);
            }
            EJBs multiEjb = c.getAnnotation(EJBs.class);
            if (multiEjb != null) {
                for (EJB ejb : multiEjb.value()) {
                    bindClassLevelEjb(ejb, null, registry, beanManager, namingProvider);
                }
            }
            Resource singleRes = c.getAnnotation(Resource.class);
            if (singleRes != null) {
                bindClassLevelResource(singleRes, beanManager, namingProvider, transactionProvider);
            }
            Resources multiRes = c.getAnnotation(Resources.class);
            if (multiRes != null) {
                for (Resource res : multiRes.value()) {
                    bindClassLevelResource(res, beanManager, namingProvider, transactionProvider);
                }
            }
            for (Field f : c.getDeclaredFields()) {
                EJB ejb = f.getAnnotation(EJB.class);
                if (ejb != null) {
                    bindMemberEjbEnc(ejb, f.getType(), c, f.getName(), registry, beanManager, namingProvider);
                }
                Resource res = f.getAnnotation(Resource.class);
                if (res != null) {
                    bindMemberResourceEnc(res, f.getType(), c, f.getName(), beanManager, namingProvider, transactionProvider);
                }
            }
            for (Method m : c.getDeclaredMethods()) {
                EJB ejb = m.getAnnotation(EJB.class);
                if (ejb != null && m.getParameterCount() == 1) {
                    bindMemberEjbEnc(ejb, m.getParameterTypes()[0], c, setterPropertyName(m.getName()),
                            registry, beanManager, namingProvider);
                }
                Resource res = m.getAnnotation(Resource.class);
                if (res != null && m.getParameterCount() == 1) {
                    bindMemberResourceEnc(res, m.getParameterTypes()[0], c, setterPropertyName(m.getName()),
                            beanManager, namingProvider, transactionProvider);
                }
            }
        }
    }

    private static void bindMemberResourceEnc(Resource res,
                                              Class<?> memberType,
                                              Class<?> declaringClass,
                                              String defaultName,
                                              BeanManager beanManager,
                                              NamingProvider namingProvider,
                                              TransactionProvider transactionProvider) throws NamingException {
        Object value = null;
        if (SessionContext.class.isAssignableFrom(memberType) || memberType == EJBContext.class) {
            Bean<?> bean = beanManager.resolve(beanManager.getBeans(SessionContext.class));
            value = beanManager.getReference(bean, SessionContext.class, beanManager.createCreationalContext(bean));
        } else if (memberType == UserTransaction.class) {
            value = transactionProvider.getUserTransaction();
        } else if (memberType == jakarta.transaction.TransactionSynchronizationRegistry.class) {
            value = transactionProvider.getTransactionSynchronizationRegistry();
        } else if (memberType == TimerService.class) {
            Bean<?> bean = beanManager.resolve(beanManager.getBeans(TimerService.class));
            value = beanManager.getReference(bean, TimerService.class, beanManager.createCreationalContext(bean));
        } else if (!res.lookup().isBlank()) {
            String target = res.lookup().startsWith("java:") ? res.lookup() : "java:comp/env/" + res.lookup();
            value = (NamingReference) () -> {
                try {
                    return namingProvider.lookup(target);
                } catch (NamingException ex) {
                    throw new EJBException("Failed lookup for @Resource '" + target + "'", ex);
                }
            };
        }
        if (value == null) {
            return;
        }
        if (!res.name().isBlank()) {
            String explicitName = res.name().startsWith("java:") ? res.name() : "java:comp/env/" + res.name();
            namingProvider.bind(explicitName, value);
        }
        namingProvider.bind("java:comp/env/" + declaringClass.getName() + "/" + defaultName, value);
    }

    private static void bindMemberEjbEnc(EJB ejb,
                                         Class<?> memberType,
                                         Class<?> declaringClass,
                                         String defaultName,
                                         EjbRegistry registry,
                                         BeanManager beanManager,
                                         NamingProvider namingProvider) throws NamingException {
        NamingReference ref = createEjbNamingReference(ejb, memberType, registry, beanManager, namingProvider);
        if (ref == null) {
            return;
        }
        if (!ejb.name().isBlank()) {
            String explicitName = ejb.name().startsWith("java:") ? ejb.name() : "java:comp/env/" + ejb.name();
            namingProvider.bind(explicitName, ref);
        }
        namingProvider.bind("java:comp/env/" + declaringClass.getName() + "/" + defaultName, ref);
    }

    private static NamingReference createEjbNamingReference(EJB ejb,
                                                            Class<?> fallbackViewType,
                                                            EjbRegistry registry,
                                                            BeanManager beanManager,
                                                            NamingProvider namingProvider) {
        if (!ejb.lookup().isBlank()) {
            String lookupTarget = ejb.lookup();
            return () -> {
                try {
                    return namingProvider.lookup(lookupTarget);
                } catch (NamingException ex) {
                    throw new EJBException("Failed lookup for @EJB '" + lookupTarget + "'", ex);
                }
            };
        }
        Class<?> viewType = ejb.beanInterface() != Object.class ? ejb.beanInterface()
                : (fallbackViewType != Object.class ? fallbackViewType : null);
        EjbBeanDescriptor target = null;
        if (!ejb.beanName().isBlank()) {
            target = registry.findByName(ejb.beanName()).orElse(null);
        } else if (viewType != null) {
            Class<?> req = viewType;
            List<EjbBeanDescriptor> matches = registry.allDescriptors().stream()
                    .filter(d -> d.isValidView(req))
                    .toList();
            if (matches.size() == 1) {
                target = matches.get(0);
            }
        }
        if (target == null) {
            return null;
        }
        EjbBeanDescriptor resolvedTarget = target;
        Class<?> resolvedView = viewType != null ? viewType
                : (resolvedTarget.allClientViews().size() == 1 ? resolvedTarget.allClientViews().get(0) : resolvedTarget.beanClass());
        return () -> {
            Object early = IN_CONSTRUCTION.get().get(resolvedTarget.beanClass());
            if (early != null && resolvedTarget.type() != SessionBeanType.STATEFUL) {
                return EjbViewProxy.wrapIfInterface(resolvedTarget, resolvedView, early);
            }
            Set<Bean<?>> beans = beanManager.getBeans(
                    resolvedTarget.beanClass(), EjbName.Literal.of(resolvedTarget.ejbName()));
            if (beans.isEmpty()) {
                beans = beanManager.getBeans(resolvedTarget.beanClass(), jakarta.enterprise.inject.Default.Literal.INSTANCE);
            }
            Bean<?> bean = beanManager.resolve(beans);
            Object ref = beanManager.getReference(
                    bean, resolvedTarget.beanClass(), beanManager.createCreationalContext(bean));
            if (resolvedTarget.type() == SessionBeanType.STATEFUL) {
                registry.bindInstanceDescriptor(ref, resolvedTarget);
            }
            return EjbViewProxy.wrapIfInterface(resolvedTarget, resolvedView, ref);
        };
    }

    private static void bindClassLevelEjb(EJB ejb,
                                          Class<?> fallbackViewType,
                                          EjbRegistry registry,
                                          BeanManager beanManager,
                                          NamingProvider namingProvider) throws NamingException {
        if (ejb.name().isBlank()) {
            return;
        }
        String jndiName = ejb.name().startsWith("java:") ? ejb.name() : "java:comp/env/" + ejb.name();
        if (!ejb.lookup().isBlank()) {
            NamingReference linkRef = () -> {
                try {
                    return namingProvider.lookup(ejb.lookup());
                } catch (NamingException ex) {
                    throw new EJBException("Failed lookup for class-level @EJB '" + ejb.name() + "'", ex);
                }
            };
            namingProvider.bind(jndiName, linkRef);
            return;
        }
        Class<?> viewType = ejb.beanInterface() != Object.class ? ejb.beanInterface()
                : (fallbackViewType != Object.class ? fallbackViewType : null);
        EjbBeanDescriptor target = null;
        if (!ejb.beanName().isBlank()) {
            target = registry.findByName(ejb.beanName()).orElse(null);
        } else if (viewType != null) {
            List<EjbBeanDescriptor> matches = registry.allDescriptors().stream()
                    .filter(d -> d.isValidView(viewType))
                    .toList();
            if (matches.size() == 1) {
                target = matches.get(0);
            }
        }
        if (target == null) {
            return;
        }
        EjbBeanDescriptor resolvedTarget = target;
        Class<?> resolvedView = viewType != null ? viewType : resolvedTarget.beanClass();
        NamingReference ref = () -> {
            Set<Bean<?>> beans = beanManager.getBeans(
                    resolvedTarget.beanClass(), EjbName.Literal.of(resolvedTarget.ejbName()));
            if (beans.isEmpty()) {
                beans = beanManager.getBeans(resolvedTarget.beanClass(), jakarta.enterprise.inject.Default.Literal.INSTANCE);
            }
            Bean<?> bean = beanManager.resolve(beans);
            Object instance = beanManager.getReference(
                    bean, resolvedTarget.beanClass(), beanManager.createCreationalContext(bean));
            if (resolvedTarget.type() == SessionBeanType.STATEFUL) {
                registry.bindInstanceDescriptor(instance, resolvedTarget);
            }
            return EjbViewProxy.wrapIfInterface(resolvedTarget, resolvedView, instance);
        };
        namingProvider.bind(jndiName, ref);
    }

    private static void bindClassLevelResource(Resource res,
                                               BeanManager beanManager,
                                               NamingProvider namingProvider,
                                               TransactionProvider transactionProvider) throws NamingException {
        if (res.name().isBlank()) {
            return;
        }
        String jndiName = res.name().startsWith("java:") ? res.name() : "java:comp/env/" + res.name();
        Class<?> type = res.type();
        if (SessionContext.class.isAssignableFrom(type) || type == EJBContext.class) {
            Bean<?> bean = beanManager.resolve(beanManager.getBeans(SessionContext.class));
            namingProvider.bind(jndiName, beanManager.getReference(
                    bean, SessionContext.class, beanManager.createCreationalContext(bean)));
        } else if (type == UserTransaction.class) {
            namingProvider.bind(jndiName, transactionProvider.getUserTransaction());
        } else if (type == TimerService.class) {
            Bean<?> bean = beanManager.resolve(beanManager.getBeans(TimerService.class));
            namingProvider.bind(jndiName, beanManager.getReference(
                    bean, TimerService.class, beanManager.createCreationalContext(bean)));
        } else if (!res.lookup().isBlank()) {
            NamingReference ref = () -> {
                try {
                    return namingProvider.lookup(res.lookup());
                } catch (NamingException ex) {
                    throw new EJBException("Failed lookup for class-level @Resource '" + res.name() + "'", ex);
                }
            };
            namingProvider.bind(jndiName, ref);
        }
    }

    private static List<Field> findAnnotatedFields(Class<?> targetClass,
                                                   Class<? extends java.lang.annotation.Annotation> annotation) {
        List<Field> fields = new ArrayList<>();
        for (Class<?> c = targetClass; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field field : c.getDeclaredFields()) {
                if (field.isAnnotationPresent(annotation)) {
                    fields.add(field);
                }
            }
        }
        return fields;
    }

    private static List<Method> findAnnotatedSetters(Class<?> targetClass,
                                                     Class<? extends java.lang.annotation.Annotation> annotation) {
        List<Method> methods = new ArrayList<>();
        for (Class<?> c = targetClass; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Method method : c.getDeclaredMethods()) {
                if (method.isAnnotationPresent(annotation)) {
                    if (method.getParameterCount() != 1) {
                        throw new EJBException("@" + annotation.getSimpleName() + " setter method "
                                + method.getName() + " must accept exactly 1 parameter");
                    }
                    methods.add(method);
                }
            }
        }
        return methods;
    }

    private static void setField(Object instance, Field field, Object value) {
        try {
            if (!field.canAccess(instance)) {
                field.setAccessible(true);
            }
            field.set(instance, value);
        } catch (IllegalAccessException ex) {
            throw new EJBException("Failed to inject field " + field.getName(), ex);
        }
    }

    private static void invokeSetter(Object instance, Method setter, Object value) {
        try {
            if (!setter.canAccess(instance)) {
                setter.setAccessible(true);
            }
            setter.invoke(instance, value);
        } catch (IllegalAccessException | InvocationTargetException ex) {
            throw new EJBException("Failed to invoke setter " + setter.getName(), ex);
        }
    }

    private static String setterPropertyName(String methodName) {
        if (methodName.startsWith("set") && methodName.length() > 3) {
            return Character.toLowerCase(methodName.charAt(3)) + methodName.substring(4);
        }
        return methodName;
    }
}
