package dev.thihup.caleb.core.interceptor;

import dev.thihup.caleb.core.context.EjbInvocationContext;
import dev.thihup.caleb.core.descriptor.EjbJarDescriptor;
import dev.thihup.caleb.core.metadata.EjbBeanDescriptor;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.ejb.EJBException;
import jakarta.ejb.Timer;
import jakarta.enterprise.inject.spi.Bean;
import jakarta.enterprise.inject.spi.BeanManager;
import jakarta.interceptor.AroundConstruct;
import jakarta.interceptor.AroundInvoke;
import jakarta.interceptor.AroundTimeout;
import jakarta.interceptor.ExcludeClassInterceptors;
import jakarta.interceptor.ExcludeDefaultInterceptors;
import jakarta.interceptor.Interceptors;
import jakarta.interceptor.InvocationContext;

import java.lang.annotation.Annotation;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Resolves and executes EJB XML interceptor chains ({@code <interceptor-binding>}) and
 * {@code @AroundTimeout} interceptor chains, honoring {@code @ExcludeDefaultInterceptors}
 * and {@code @ExcludeClassInterceptors} (Spec Chapter 12).
 */
public final class EjbInterceptorChain {

    private static final Map<Object, Map<Class<?>, Object>> INSTANCE_INTERCEPTORS =
            Collections.synchronizedMap(new WeakHashMap<>());

    private EjbInterceptorChain() {
    }

    public record InterceptorStep(Object target, Method method) {
    }

    @FunctionalInterface
    public interface TerminalAction {
        Object invoke(InvocationContext context) throws Exception;
    }

    public static List<InterceptorStep> resolveAroundInvokeSteps(
            EjbBeanDescriptor descriptor,
            Object targetInstance,
            Method businessMethod,
            EjbJarDescriptor xmlDescriptor,
            BeanManager beanManager) {
        if (descriptor == null) {
            return List.of();
        }
        EjbJarDescriptor effectiveXml = xmlDescriptor != null ? xmlDescriptor : EjbJarDescriptor.EMPTY;
        List<Class<?>> interceptorClasses = resolveAllInterceptorClasses(
                descriptor.beanClass(), descriptor.ejbName(), businessMethod, effectiveXml);

        List<InterceptorStep> steps = new ArrayList<>();
        if (!interceptorClasses.isEmpty()) {
            steps.addAll(collectMethodSteps(
                    interceptorClasses, targetInstance, AroundInvoke.class, effectiveXml, beanManager));
        }

        // Append bean class @AroundInvoke and XML <around-invoke> methods in superclass -> subclass order
        if (targetInstance != null) {
            Set<Method> beanAroundInvokes = new LinkedHashSet<>(
                    findAnnotatedMethodsInHierarchy(descriptor.beanClass(), AroundInvoke.class));
            EjbJarDescriptor.SessionBeanXml sessionXml =
                    effectiveXml.findSessionBean(descriptor.ejbName(), descriptor.beanClass()).orElse(null);
            if (sessionXml != null && !sessionXml.aroundInvokeMethods().isEmpty()) {
                beanAroundInvokes.addAll(resolveXmlDeclaredMethods(
                        descriptor.beanClass(), sessionXml.aroundInvokeMethods(), true));
            }
            // Sort by class hierarchy depth (superclass first, subclass last)
            List<Method> ordered = new ArrayList<>(beanAroundInvokes);
            ordered.sort((m1, m2) -> Integer.compare(hierarchyDepth(m1.getDeclaringClass()), hierarchyDepth(m2.getDeclaringClass())));
            for (Method m : ordered) {
                steps.add(new InterceptorStep(targetInstance, m));
            }
        }
        return steps;
    }

    public static <X> X invokeAroundConstruct(
            EjbBeanDescriptor descriptor,
            EjbJarDescriptor xmlDescriptor,
            BeanManager beanManager,
            java.util.function.Supplier<X> producer) {
        if (descriptor == null) {
            return producer.get();
        }
        EjbJarDescriptor effectiveXml = xmlDescriptor != null ? xmlDescriptor : EjbJarDescriptor.EMPTY;
        Set<Class<?>> interceptorClasses = new LinkedHashSet<>(resolveAllInterceptorClasses(
                descriptor.beanClass(), descriptor.ejbName(), null, effectiveXml));
        Constructor<?> ctor = null;
        try {
            ctor = descriptor.beanClass().getDeclaredConstructor();
            Interceptors ctorAnn = ctor.getAnnotation(Interceptors.class);
            if (ctorAnn != null) {
                for (Class<?> cls : ctorAnn.value()) {
                    interceptorClasses.add(cls);
                }
            }
        } catch (NoSuchMethodException ignored) {
            // No no-arg constructor
        }
        if (interceptorClasses.isEmpty()) {
            return producer.get();
        }
        List<InterceptorStep> steps = new ArrayList<>();
        Map<Class<?>, Object> createdInterceptors = new ConcurrentHashMap<>();
        for (Class<?> cls : interceptorClasses) {
            List<Method> methods = findAnnotatedMethodsInHierarchy(cls, AroundConstruct.class);
            if (methods.isEmpty()) {
                continue;
            }
            Object interceptorObj = createdInterceptors.computeIfAbsent(
                    cls, k -> instantiateInterceptor(k, beanManager));
            for (Method m : methods) {
                steps.add(new InterceptorStep(interceptorObj, m));
            }
        }
        if (steps.isEmpty()) {
            return producer.get();
        }
        java.util.concurrent.atomic.AtomicReference<X> produced = new java.util.concurrent.atomic.AtomicReference<>();
        Constructor<?> finalCtor = ctor;
        ChainedInvocationContext ctx = new ChainedInvocationContext(
                null, null, finalCtor, null, new Object[0], new HashMap<>(), steps, ic -> {
            X instance = producer.get();
            produced.set(instance);
            if (ic instanceof ChainedInvocationContext cic) {
                cic.setTarget(dev.thihup.caleb.core.context.EjbInvocationContext.unwrapProxyInstance(instance));
            }
            return null;
        });
        try {
            ctx.proceed();
        } catch (RuntimeException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new EJBException("@AroundConstruct interceptor failed for " + descriptor.ejbName(), ex);
        }
        X instance = produced.get();
        if (instance != null && !createdInterceptors.isEmpty()) {
            Object unwrapped = dev.thihup.caleb.core.context.EjbInvocationContext.unwrapProxyInstance(instance);
            INSTANCE_INTERCEPTORS.computeIfAbsent(unwrapped, k -> new ConcurrentHashMap<>())
                    .putAll(createdInterceptors);
        }
        return instance != null ? instance : producer.get();
    }

    public static void invokeLifecycle(
            EjbBeanDescriptor descriptor,
            Object targetInstance,
            Class<? extends Annotation> lifecycleAnn,
            EjbJarDescriptor xmlDescriptor,
            BeanManager beanManager,
            Runnable terminalAction) {
        if (descriptor == null || targetInstance == null) {
            terminalAction.run();
            return;
        }
        EjbJarDescriptor effectiveXml = xmlDescriptor != null ? xmlDescriptor : EjbJarDescriptor.EMPTY;
        List<Class<?>> interceptorClasses = resolveAllInterceptorClasses(
                descriptor.beanClass(), descriptor.ejbName(), null, effectiveXml);
        List<InterceptorStep> steps = collectLifecycleSteps(
                interceptorClasses, targetInstance, lifecycleAnn, effectiveXml, beanManager);
        Runnable fullTerminal = () -> {
            terminalAction.run();
            invokeBeanXmlLifecycleMethods(descriptor, targetInstance, lifecycleAnn, effectiveXml);
        };
        if (steps.isEmpty()) {
            fullTerminal.run();
            return;
        }
        ChainedInvocationContext ctx = new ChainedInvocationContext(
                targetInstance, null, null, null, new Object[0], new HashMap<>(), steps, ic -> {
            fullTerminal.run();
            return null;
        });
        try {
            ctx.proceed();
        } catch (RuntimeException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new EJBException("Lifecycle interceptor failed for " + descriptor.ejbName(), ex);
        }
    }

    private static void invokeBeanXmlLifecycleMethods(EjbBeanDescriptor descriptor,
                                                      Object targetInstance,
                                                      Class<? extends Annotation> lifecycleAnn,
                                                      EjbJarDescriptor xml) {
        EjbJarDescriptor.SessionBeanXml sb = xml.findSessionBean(descriptor.ejbName(), descriptor.beanClass()).orElse(null);
        if (sb == null) {
            return;
        }
        List<EjbJarDescriptor.InterceptorMethodXml> xmlMethods =
                lifecycleAnn == PostConstruct.class ? sb.postConstructMethods()
                        : (lifecycleAnn == PreDestroy.class ? sb.preDestroyMethods() : List.of());
        if (xmlMethods.isEmpty()) {
            return;
        }
        for (Method m : resolveXmlDeclaredMethods(descriptor.beanClass(), xmlMethods, false)) {
            if (m.getParameterCount() != 0 || m.isAnnotationPresent(lifecycleAnn)) {
                continue;
            }
            try {
                m.setAccessible(true);
                m.invoke(targetInstance);
            } catch (InvocationTargetException ex) {
                Throwable cause = ex.getCause();
                if (cause instanceof RuntimeException re) {
                    throw re;
                }
                throw new EJBException("XML lifecycle callback " + m.getName() + " failed",
                        cause instanceof Exception e ? e : ex);
            } catch (Exception ex) {
                throw new EJBException("Failed to invoke XML lifecycle callback " + m.getName(), ex);
            }
        }
    }

    public static List<InterceptorStep> resolveXmlAroundInvokeSteps(
            EjbBeanDescriptor descriptor,
            Method businessMethod,
            EjbJarDescriptor xmlDescriptor,
            BeanManager beanManager) {
        return resolveAroundInvokeSteps(descriptor, null, businessMethod, xmlDescriptor, beanManager);
    }

    public static Object invokeTimeoutWithAroundTimeout(
            EjbBeanDescriptor descriptor,
            Object beanInstance,
            Method callbackMethod,
            Timer timer,
            EjbJarDescriptor xmlDescriptor,
            BeanManager beanManager,
            TerminalAction terminalAction) throws Exception {
        return invokeTimeoutWithAroundTimeout(
                descriptor, beanInstance, callbackMethod, timer, xmlDescriptor, beanManager, new HashMap<>(), terminalAction);
    }

    public static Object invokeTimeoutWithAroundTimeout(
            EjbBeanDescriptor descriptor,
            Object beanInstance,
            Method callbackMethod,
            Timer timer,
            EjbJarDescriptor xmlDescriptor,
            BeanManager beanManager,
            Map<String, Object> contextData,
            TerminalAction terminalAction) throws Exception {
        Class<?> beanClass = descriptor.beanClass();
        EjbJarDescriptor effectiveXml = xmlDescriptor != null ? xmlDescriptor : EjbJarDescriptor.EMPTY;

        List<Class<?>> interceptorClasses = resolveAllInterceptorClasses(
                beanClass, descriptor.ejbName(), callbackMethod, effectiveXml);

        List<InterceptorStep> steps = new ArrayList<>(
                collectMethodSteps(interceptorClasses, beanInstance, AroundTimeout.class, effectiveXml, beanManager));

        for (Method beanAroundTimeout : findAnnotatedMethodsInHierarchy(beanClass, AroundTimeout.class)) {
            steps.add(new InterceptorStep(beanInstance, beanAroundTimeout));
        }

        Object[] params = (callbackMethod != null && callbackMethod.getParameterCount() == 1)
                ? new Object[]{timer}
                : new Object[0];
        ChainedInvocationContext ctx = new ChainedInvocationContext(
                beanInstance, callbackMethod, timer, params, contextData != null ? contextData : new HashMap<>(), steps, ic -> {
            EjbInvocationContext.setPendingContextData(ic.getContextData());
            try {
                return terminalAction.invoke(ic);
            } finally {
                EjbInvocationContext.consumePendingContextData();
            }
        });
        return ctx.proceed();
    }

    private static List<Class<?>> resolveAllInterceptorClasses(
            Class<?> beanClass,
            String ejbName,
            Method method,
            EjbJarDescriptor xmlDescriptor) {
        // Check <interceptor-order> total ordering (method-level first, then class-level)
        if (method != null) {
            for (EjbJarDescriptor.InterceptorBindingXml binding : xmlDescriptor.interceptorBindings()) {
                if (binding.totalOrder() && binding.isMethodScopeFor(ejbName, method)) {
                    Set<Class<?>> ordered = new LinkedHashSet<>();
                    for (String cls : binding.interceptorClasses()) {
                        ordered.add(loadClass(cls));
                    }
                    return List.copyOf(ordered);
                }
            }
        }
        for (EjbJarDescriptor.InterceptorBindingXml binding : xmlDescriptor.interceptorBindings()) {
            if (binding.totalOrder() && binding.isClassScopeFor(ejbName)) {
                Set<Class<?>> ordered = new LinkedHashSet<>();
                for (String cls : binding.interceptorClasses()) {
                    ordered.add(loadClass(cls));
                }
                if (method != null) {
                    Interceptors methodAnn = method.getAnnotation(Interceptors.class);
                    if (methodAnn != null) {
                        for (Class<?> cls : methodAnn.value()) {
                            ordered.add(cls);
                        }
                    }
                    addXmlClassesForScope(xmlDescriptor.interceptorBindings(), ejbName, method, method, ordered);
                }
                return List.copyOf(ordered);
            }
        }

        boolean excludeDefault = isExcludeDefault(beanClass, ejbName, method, xmlDescriptor);
        boolean excludeClass = isExcludeClass(beanClass, ejbName, method, xmlDescriptor);

        Set<Class<?>> result = new LinkedHashSet<>();
        if (!excludeDefault) {
            addXmlClassesForScope(xmlDescriptor.interceptorBindings(), "*", null, null, result);
        }
        if (!excludeClass) {
            addAnnotatedClassInterceptors(beanClass, result);
            addXmlClassesForScope(xmlDescriptor.interceptorBindings(), ejbName, null, null, result);
        }
        if (method != null) {
            Interceptors methodAnn = method.getAnnotation(Interceptors.class);
            if (methodAnn != null) {
                for (Class<?> cls : methodAnn.value()) {
                    result.add(cls);
                }
            }
            addXmlClassesForScope(xmlDescriptor.interceptorBindings(), ejbName, method, method, result);
        }
        return List.copyOf(result);
    }

    private static void addAnnotatedClassInterceptors(Class<?> beanClass, Set<Class<?>> out) {
        List<Class<?>> hierarchy = new ArrayList<>();
        for (Class<?> current = beanClass; current != null && current != Object.class; current = current.getSuperclass()) {
            hierarchy.add(0, current);
        }
        for (Class<?> current : hierarchy) {
            Interceptors ann = current.getDeclaredAnnotation(Interceptors.class);
            if (ann != null) {
                for (Class<?> cls : ann.value()) {
                    out.add(cls);
                }
            }
        }
    }

    private static boolean isExcludeDefault(Class<?> beanClass,
                                            String ejbName,
                                            Method method,
                                            EjbJarDescriptor xml) {
        if (beanClass.isAnnotationPresent(ExcludeDefaultInterceptors.class)
                || (method != null && method.isAnnotationPresent(ExcludeDefaultInterceptors.class))) {
            return true;
        }
        for (EjbJarDescriptor.InterceptorBindingXml binding : xml.interceptorBindings()) {
            if (binding.excludeDefaultInterceptors()
                    && (binding.isClassScopeFor(ejbName) || (method != null && binding.isMethodScopeFor(ejbName, method)))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isExcludeClass(Class<?> beanClass,
                                          String ejbName,
                                          Method method,
                                          EjbJarDescriptor xml) {
        if (method != null && method.isAnnotationPresent(ExcludeClassInterceptors.class)) {
            return true;
        }
        if (method != null) {
            for (EjbJarDescriptor.InterceptorBindingXml binding : xml.interceptorBindings()) {
                if (binding.excludeClassInterceptors() && binding.isMethodScopeFor(ejbName, method)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void addXmlClassesForScope(List<EjbJarDescriptor.InterceptorBindingXml> bindings,
                                              String targetEjbName,
                                              Method requiredMethod,
                                              Method matchedMethod,
                                              Set<Class<?>> out) {
        for (EjbJarDescriptor.InterceptorBindingXml binding : bindings) {
            boolean matches;
            if ("*".equals(targetEjbName)) {
                matches = binding.isDefaultScope();
            } else if (requiredMethod == null) {
                matches = binding.isClassScopeFor(targetEjbName);
            } else {
                matches = binding.isMethodScopeFor(targetEjbName, matchedMethod);
            }
            if (matches) {
                for (String className : binding.interceptorClasses()) {
                    out.add(loadClass(className));
                }
            }
        }
    }

    private static List<InterceptorStep> collectMethodSteps(List<Class<?>> interceptorClasses,
                                                            Object targetInstance,
                                                            Class<? extends Annotation> annotation,
                                                            EjbJarDescriptor xmlDescriptor,
                                                            BeanManager beanManager) {
        List<InterceptorStep> steps = new ArrayList<>();
        for (Class<?> interceptorClass : interceptorClasses) {
            Set<Method> methods = new LinkedHashSet<>(findAnnotatedMethodsInHierarchy(interceptorClass, annotation));
            if (annotation == AroundInvoke.class && xmlDescriptor != null) {
                for (EjbJarDescriptor.InterceptorDefXml def : xmlDescriptor.interceptors()) {
                    if (interceptorClass.getName().equals(def.interceptorClass())) {
                        methods.addAll(resolveXmlDeclaredMethods(interceptorClass, def.aroundInvokeMethods(), true));
                    }
                }
            }
            if (methods.isEmpty()) {
                continue;
            }
            Object instance = getOrCreateInterceptor(targetInstance, interceptorClass, beanManager);
            for (Method method : methods) {
                steps.add(new InterceptorStep(instance, method));
            }
        }
        return steps;
    }

    private static List<InterceptorStep> collectLifecycleSteps(List<Class<?>> interceptorClasses,
                                                               Object targetInstance,
                                                               Class<? extends Annotation> lifecycleAnn,
                                                               EjbJarDescriptor xmlDescriptor,
                                                               BeanManager beanManager) {
        List<InterceptorStep> steps = new ArrayList<>();
        for (Class<?> interceptorClass : interceptorClasses) {
            Set<Method> methods = new LinkedHashSet<>();
            for (Method m : findAnnotatedMethodsInHierarchy(interceptorClass, lifecycleAnn)) {
                if (m.getParameterCount() == 1 && m.getParameterTypes()[0] == InvocationContext.class) {
                    methods.add(m);
                }
            }
            if (xmlDescriptor != null) {
                for (EjbJarDescriptor.InterceptorDefXml def : xmlDescriptor.interceptors()) {
                    if (interceptorClass.getName().equals(def.interceptorClass())) {
                        List<EjbJarDescriptor.InterceptorMethodXml> xmlMethods =
                                lifecycleAnn == PostConstruct.class ? def.postConstructMethods()
                                        : (lifecycleAnn == PreDestroy.class ? def.preDestroyMethods() : List.of());
                        methods.addAll(resolveXmlDeclaredMethods(interceptorClass, xmlMethods, true));
                    }
                }
            }
            if (methods.isEmpty()) {
                continue;
            }
            Object instance = getOrCreateInterceptor(targetInstance, interceptorClass, beanManager);
            for (Method method : methods) {
                steps.add(new InterceptorStep(instance, method));
            }
        }
        return steps;
    }

    private static List<Method> resolveXmlDeclaredMethods(Class<?> targetClass,
                                                          List<EjbJarDescriptor.InterceptorMethodXml> xmlMethods,
                                                          boolean requireInvocationContextParam) {
        if (xmlMethods == null || xmlMethods.isEmpty()) {
            return List.of();
        }
        List<Method> result = new ArrayList<>();
        for (EjbJarDescriptor.InterceptorMethodXml xm : xmlMethods) {
            for (Class<?> current = targetClass; current != null && current != Object.class; current = current.getSuperclass()) {
                if (xm.className() != null && !xm.className().equals(current.getName())) {
                    continue;
                }
                for (Method m : current.getDeclaredMethods()) {
                    if (!m.isSynthetic() && !m.isBridge() && m.getName().equals(xm.methodName())) {
                        if (!requireInvocationContextParam
                                || (m.getParameterCount() == 1 && m.getParameterTypes()[0] == InvocationContext.class)) {
                            result.add(m);
                            break;
                        }
                    }
                }
            }
        }
        return result;
    }

    private static Object getOrCreateInterceptor(Object targetInstance,
                                                 Class<?> interceptorClass,
                                                 BeanManager beanManager) {
        if (targetInstance == null) {
            return instantiateInterceptor(interceptorClass, beanManager);
        }
        Map<Class<?>, Object> perTarget = INSTANCE_INTERCEPTORS.computeIfAbsent(
                targetInstance, k -> new ConcurrentHashMap<>());
        return perTarget.computeIfAbsent(
                interceptorClass, k -> instantiateInterceptor(interceptorClass, beanManager));
    }

    @SuppressWarnings("unchecked")
    private static Object instantiateInterceptor(Class<?> interceptorClass, BeanManager beanManager) {
        try {
            Constructor<?> ctor = interceptorClass.getDeclaredConstructor();
            ctor.setAccessible(true);
            Object instance = ctor.newInstance();
            if (beanManager != null) {
                dev.thihup.caleb.core.cdi.EjbRegistry registry = resolveSingleBean(beanManager, dev.thihup.caleb.core.cdi.EjbRegistry.class);
                dev.thihup.caleb.spi.NamingProvider namingProvider = resolveSingleBean(beanManager, dev.thihup.caleb.spi.NamingProvider.class);
                dev.thihup.caleb.spi.TransactionProvider txProvider = resolveSingleBean(beanManager, dev.thihup.caleb.spi.TransactionProvider.class);
                if (registry != null && namingProvider != null && txProvider != null) {
                    dev.thihup.caleb.core.cdi.EjbInjectionTarget.injectExternal(
                            instance, (Class<Object>) interceptorClass,
                            registry, beanManager, namingProvider, txProvider);
                }
                injectCdiMembers(instance, (Class<Object>) interceptorClass, beanManager);
            }
            return instance;
        } catch (Exception ex) {
            throw new EJBException("Failed to instantiate EJB interceptor class " + interceptorClass.getName(), ex);
        }
    }

    private static <T> void injectCdiMembers(T instance, Class<T> interceptorClass, BeanManager beanManager) {
        jakarta.enterprise.inject.spi.AnnotatedType<T> annotatedType = beanManager.createAnnotatedType(interceptorClass);
        jakarta.enterprise.inject.spi.InjectionTarget<T> injectionTarget =
                beanManager.getInjectionTargetFactory(annotatedType).createInjectionTarget(null);
        jakarta.enterprise.context.spi.CreationalContext<T> creationalContext =
                beanManager.createCreationalContext(null);
        injectionTarget.inject(instance, creationalContext);
    }

    private static <T> T resolveSingleBean(BeanManager beanManager, Class<T> type) {
        Set<Bean<?>> beans = beanManager.getBeans(type);
        if (beans.isEmpty()) {
            return null;
        }
        Bean<?> bean = beanManager.resolve(beans);
        if (bean == null) {
            return null;
        }
        return type.cast(beanManager.getReference(bean, type, beanManager.createCreationalContext(bean)));
    }

    private static Class<?> loadClass(String className) {
        ClassLoader cl = Thread.currentThread().getContextClassLoader();
        try {
            return Class.forName(className, false, cl != null ? cl : EjbInterceptorChain.class.getClassLoader());
        } catch (ClassNotFoundException ex) {
            throw new EJBException("Interceptor class not found in ejb-jar.xml: " + className, ex);
        }
    }

    private static int hierarchyDepth(Class<?> clazz) {
        int depth = 0;
        for (Class<?> c = clazz; c != null && c != Object.class; c = c.getSuperclass()) {
            depth++;
        }
        return depth;
    }

    private static List<Method> findAnnotatedMethodsInHierarchy(Class<?> targetClass,
                                                              Class<? extends Annotation> annotation) {
        List<Class<?>> hierarchy = new ArrayList<>();
        for (Class<?> current = targetClass; current != null && current != Object.class; current = current.getSuperclass()) {
            hierarchy.add(0, current);
        }
        List<Method> result = new ArrayList<>();
        for (int i = 0; i < hierarchy.size(); i++) {
            Class<?> current = hierarchy.get(i);
            for (Method m : current.getDeclaredMethods()) {
                if (m.isSynthetic() || m.isBridge() || !m.isAnnotationPresent(annotation)) {
                    continue;
                }
                if (isOverriddenInSubclasses(m, hierarchy, i + 1)) {
                    continue;
                }
                result.add(m);
            }
        }
        return result;
    }

    private static boolean isOverriddenInSubclasses(Method method, List<Class<?>> hierarchy, int startIdx) {
        if (java.lang.reflect.Modifier.isPrivate(method.getModifiers())) {
            return false;
        }
        for (int j = startIdx; j < hierarchy.size(); j++) {
            Class<?> sub = hierarchy.get(j);
            try {
                Method subMethod = sub.getDeclaredMethod(method.getName(), method.getParameterTypes());
                if (!subMethod.isSynthetic() && !subMethod.isBridge()) {
                    return true;
                }
            } catch (NoSuchMethodException ignored) {
                // Not overridden in this subclass
            }
        }
        return false;
    }

    public static final class ChainedInvocationContext implements InvocationContext {
        private Object target;
        private final Method method;
        private final Constructor<?> constructor;
        private final Object timer;
        private Object[] parameters;
        private final Map<String, Object> contextData;
        private final List<InterceptorStep> steps;
        private final TerminalAction terminalAction;
        private int index = 0;

        public ChainedInvocationContext(Object target,
                                        Method method,
                                        Object timer,
                                        Object[] parameters,
                                        List<InterceptorStep> steps,
                                        TerminalAction terminalAction) {
            this(target, method, null, timer, parameters, new HashMap<>(), steps, terminalAction);
        }

        public ChainedInvocationContext(Object target,
                                        Method method,
                                        Object timer,
                                        Object[] parameters,
                                        Map<String, Object> contextData,
                                        List<InterceptorStep> steps,
                                        TerminalAction terminalAction) {
            this(target, method, null, timer, parameters, contextData, steps, terminalAction);
        }

        public ChainedInvocationContext(Object target,
                                        Method method,
                                        Constructor<?> constructor,
                                        Object timer,
                                        Object[] parameters,
                                        Map<String, Object> contextData,
                                        List<InterceptorStep> steps,
                                        TerminalAction terminalAction) {
            this.target = target;
            this.method = method;
            this.constructor = constructor;
            this.timer = timer;
            this.parameters = parameters != null ? parameters : new Object[0];
            this.contextData = contextData != null ? contextData : new HashMap<>();
            this.steps = steps;
            this.terminalAction = terminalAction;
        }

        void setTarget(Object target) {
            this.target = target;
        }

        @Override
        public Object getTarget() {
            return target;
        }

        @Override
        public Object getTimer() {
            return timer;
        }

        @Override
        public Method getMethod() {
            return method;
        }

        @Override
        public Constructor<?> getConstructor() {
            return constructor;
        }

        @Override
        public Object[] getParameters() {
            if (method == null && constructor == null) {
                throw new IllegalStateException("getParameters() is not allowed in lifecycle callback interceptors");
            }
            return parameters;
        }

        @Override
        public void setParameters(Object[] params) {
            if (method == null && constructor == null) {
                throw new IllegalStateException("setParameters() is not allowed in lifecycle callback interceptors");
            }
            if (method != null) {
                Class<?>[] paramTypes = method.getParameterTypes();
                if (paramTypes.length == 0) {
                    if (params != null && params.length > 0) {
                        throw new IllegalArgumentException("Method " + method.getName()
                                + " takes 0 parameters, got " + params.length);
                    }
                    this.parameters = new Object[0];
                    return;
                }
                if (params == null || params.length != paramTypes.length) {
                    throw new IllegalArgumentException("Method " + method.getName()
                            + " expects " + paramTypes.length + " parameters");
                }
                for (int i = 0; i < paramTypes.length; i++) {
                    Class<?> expected = paramTypes[i];
                    Object arg = params[i];
                    if (arg == null) {
                        if (expected.isPrimitive()) {
                            throw new IllegalArgumentException("Parameter " + i + " of " + method.getName()
                                    + " is primitive " + expected.getName() + " and cannot be null");
                        }
                    } else if (!boxIfPrimitive(expected).isInstance(arg)) {
                        throw new IllegalArgumentException("Parameter " + i + " of " + method.getName()
                                + " expects " + expected.getName() + " but got " + arg.getClass().getName());
                    }
                }
                this.parameters = params.clone();
                return;
            }
            this.parameters = params != null ? params.clone() : new Object[0];
        }

        private static Class<?> boxIfPrimitive(Class<?> type) {
            if (!type.isPrimitive()) {
                return type;
            }
            if (type == int.class) return Integer.class;
            if (type == long.class) return Long.class;
            if (type == boolean.class) return Boolean.class;
            if (type == double.class) return Double.class;
            if (type == float.class) return Float.class;
            if (type == short.class) return Short.class;
            if (type == byte.class) return Byte.class;
            if (type == char.class) return Character.class;
            return type;
        }

        @Override
        public Map<String, Object> getContextData() {
            return contextData;
        }

        @Override
        public Object proceed() throws Exception {
            if (index < steps.size()) {
                InterceptorStep step = steps.get(index++);
                step.method().setAccessible(true);
                boolean beanTimeoutInterceptor = timer != null && step.target() == target;
                EjbInvocationContext.TimeoutDispatch previousDispatch = beanTimeoutInterceptor
                        ? EjbInvocationContext.getTimeoutDispatch() : null;
                if (beanTimeoutInterceptor) {
                    EjbInvocationContext.setTimeoutDispatch(step.target(), step.method());
                }
                try {
                    return step.method().invoke(step.target(), this);
                } catch (InvocationTargetException ex) {
                    Throwable cause = ex.getCause();
                    if (cause instanceof Exception exception) {
                        throw exception;
                    }
                    if (cause instanceof Error error) {
                        throw error;
                    }
                    throw new EJBException(
                            cause != null ? cause.getMessage() : ex.getMessage(),
                            cause != null ? new RuntimeException(cause) : ex);
                } finally {
                    if (beanTimeoutInterceptor) {
                        EjbInvocationContext.restoreTimeoutDispatch(previousDispatch);
                    }
                }
            }
            return terminalAction.invoke(this);
        }
    }
}
