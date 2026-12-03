package dev.thihup.ejb.core.cdi;

import dev.thihup.ejb.core.metadata.EjbBeanDescriptor;
import dev.thihup.ejb.core.metadata.SessionBeanType;
import dev.thihup.ejb.core.timer.EjbTimerService;
import dev.thihup.ejb.core.timer.TimerManager;
import dev.thihup.ejb.spi.NamingProvider;
import dev.thihup.ejb.spi.NamingReference;
import dev.thihup.ejb.spi.TransactionProvider;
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
import jakarta.transaction.UserTransaction;

import javax.naming.NamingException;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Set;

/**
 * {@link InjectionTarget} decorator that performs {@link EJB} and {@link Resource} field and
 * setter injection on CDI-managed beans (both Enterprise Beans and plain CDI/Servlet clients).
 */
public class EjbInjectionTarget<X> implements InjectionTarget<X> {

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

    @Override
    public void inject(X instance, CreationalContext<X> ctx) {
        delegate.inject(instance, ctx);

        for (Field field : ejbFields) {
            EJB ejb = field.getAnnotation(EJB.class);
            Object resolved = resolveEjb(ejb, field.getType(), field.getDeclaringClass(), field.getName());
            bindOptionalEjbEnv(ejb.name(), resolved);
            setField(instance, field, resolved);
        }
        for (Method setter : ejbSetters) {
            EJB ejb = setter.getAnnotation(EJB.class);
            Object resolved = resolveEjb(ejb, setter.getParameterTypes()[0],
                    setter.getDeclaringClass(), setterPropertyName(setter.getName()));
            bindOptionalEjbEnv(ejb.name(), resolved);
            invokeSetter(instance, setter, resolved);
        }
        for (Field field : resourceFields) {
            Resource resource = field.getAnnotation(Resource.class);
            Object resolved = resolveResource(resource, field.getType(), field.getDeclaringClass(), field.getName());
            setField(instance, field, resolved);
        }
        for (Method setter : resourceSetters) {
            Resource resource = setter.getAnnotation(Resource.class);
            Object resolved = resolveResource(resource, setter.getParameterTypes()[0],
                    setter.getDeclaringClass(), setterPropertyName(setter.getName()));
            invokeSetter(instance, setter, resolved);
        }
    }

    @Override
    public void postConstruct(X instance) {
        EjbBeanDescriptor descriptor = registry.findByClass(targetClass).orElse(null);
        if (descriptor == null) {
            delegate.postConstruct(instance);
            return;
        }
        dev.thihup.ejb.core.context.EjbInvocationContext.push(new dev.thihup.ejb.core.context.EjbInvocationContext.Frame(
                descriptor, instance, descriptor.beanClass(), false, null, new HashMap<>()));
        try {
            delegate.postConstruct(instance);
        } finally {
            dev.thihup.ejb.core.context.EjbInvocationContext.pop();
        }
    }

    @Override
    public void preDestroy(X instance) {
        EjbBeanDescriptor descriptor = registry.findByClass(targetClass).orElse(null);
        if (descriptor == null) {
            delegate.preDestroy(instance);
            return;
        }
        dev.thihup.ejb.core.context.EjbInvocationContext.push(new dev.thihup.ejb.core.context.EjbInvocationContext.Frame(
                descriptor, instance, descriptor.beanClass(), false, null, new HashMap<>()));
        try {
            delegate.preDestroy(instance);
        } finally {
            dev.thihup.ejb.core.context.EjbInvocationContext.pop();
        }
    }

    @Override
    public X produce(CreationalContext<X> ctx) {
        return delegate.produce(ctx);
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
        EjbBeanDescriptor targetDescriptor;

        if (!ejb.beanName().isBlank()) {
            targetDescriptor = registry.findByName(ejb.beanName())
                    .orElseThrow(() -> new EJBException("No EJB registered with beanName='" + ejb.beanName() + "'"));
            if (!targetDescriptor.isValidView(viewType)) {
                throw new EJBException("EJB '" + ejb.beanName() + "' does not expose business view " + viewType.getName());
            }
        } else {
            List<EjbBeanDescriptor> matches = registry.allDescriptors().stream()
                    .filter(d -> d.isValidView(viewType))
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

        Bean<?> bean = beanManager.resolve(beanManager.getBeans(
                targetDescriptor.beanClass(), EjbName.Literal.of(targetDescriptor.ejbName())));
        Object reference = beanManager.getReference(
                bean, targetDescriptor.beanClass(), beanManager.createCreationalContext(bean));
        return EjbViewProxy.wrapIfInterface(viewType, reference);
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
        } else if (memberType == TimerService.class) {
            EjbBeanDescriptor ownerDescriptor = registry.findByClass(targetClass).orElse(null);
            if (ownerDescriptor != null && ownerDescriptor.type() == SessionBeanType.STATEFUL) {
                throw new IllegalStateException("TimerService is not allowed for @Stateful bean "
                        + ownerDescriptor.ejbName());
            }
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
            throw new EJBException("Failed @Resource lookup for '" + jndiName + "'", ex);
        }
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

    private void bindOptionalEjbEnv(String ejbRefName, Object value) {
        if (ejbRefName == null || ejbRefName.isBlank()) {
            return;
        }
        try {
            String name = ejbRefName.startsWith("java:") ? ejbRefName : "java:comp/env/" + ejbRefName;
            namingProvider.bind(name, value);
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
                bindClassLevelEjb(singleEjb, registry, beanManager, namingProvider);
            }
            EJBs multiEjb = c.getAnnotation(EJBs.class);
            if (multiEjb != null) {
                for (EJB ejb : multiEjb.value()) {
                    bindClassLevelEjb(ejb, registry, beanManager, namingProvider);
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
        }
    }

    private static void bindClassLevelEjb(EJB ejb,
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
        Class<?> viewType = ejb.beanInterface() != Object.class ? ejb.beanInterface() : null;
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
            Bean<?> bean = beanManager.resolve(beanManager.getBeans(
                    resolvedTarget.beanClass(), EjbName.Literal.of(resolvedTarget.ejbName())));
            Object instance = beanManager.getReference(
                    bean, resolvedTarget.beanClass(), beanManager.createCreationalContext(bean));
            return EjbViewProxy.wrapIfInterface(resolvedView, instance);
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
