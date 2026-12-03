package dev.thihup.ejb.core.interceptor;

import dev.thihup.ejb.core.context.EjbInvocationContext;
import dev.thihup.ejb.core.descriptor.EjbJarDescriptor;
import dev.thihup.ejb.core.metadata.EjbBeanDescriptor;
import jakarta.ejb.EJBException;
import jakarta.ejb.Timer;
import jakarta.enterprise.inject.spi.Bean;
import jakarta.enterprise.inject.spi.BeanManager;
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
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Resolves and executes EJB XML interceptor chains ({@code <interceptor-binding>}) and
 * {@code @AroundTimeout} interceptor chains, honoring {@code @ExcludeDefaultInterceptors}
 * and {@code @ExcludeClassInterceptors} (Spec Chapter 12).
 */
public final class EjbInterceptorChain {

    private EjbInterceptorChain() {
    }

    public record InterceptorStep(Object target, Method method) {
    }

    @FunctionalInterface
    public interface TerminalAction {
        Object invoke(InvocationContext context) throws Exception;
    }

    public static List<InterceptorStep> resolveXmlAroundInvokeSteps(
            EjbBeanDescriptor descriptor,
            Method businessMethod,
            EjbJarDescriptor xmlDescriptor,
            BeanManager beanManager) {
        if (descriptor == null || xmlDescriptor == null || xmlDescriptor.interceptorBindings().isEmpty()) {
            return List.of();
        }
        List<Class<?>> interceptorClasses = resolveXmlInterceptorClasses(
                descriptor.beanClass(), descriptor.ejbName(), businessMethod, xmlDescriptor);
        if (interceptorClasses.isEmpty()) {
            return List.of();
        }
        return collectMethodSteps(interceptorClasses, AroundInvoke.class, beanManager);
    }

    public static Object invokeTimeoutWithAroundTimeout(
            EjbBeanDescriptor descriptor,
            Object beanInstance,
            Method callbackMethod,
            Timer timer,
            EjbJarDescriptor xmlDescriptor,
            BeanManager beanManager,
            TerminalAction terminalAction) throws Exception {
        Class<?> beanClass = descriptor.beanClass();
        EjbJarDescriptor effectiveXml = xmlDescriptor != null ? xmlDescriptor : EjbJarDescriptor.EMPTY;

        boolean excludeDefault = isExcludeDefault(beanClass, descriptor.ejbName(), callbackMethod, effectiveXml);
        boolean excludeClass = isExcludeClass(beanClass, descriptor.ejbName(), callbackMethod, effectiveXml);

        Set<Class<?>> interceptorClasses = new LinkedHashSet<>();
        if (!excludeDefault) {
            addXmlClassesForScope(effectiveXml.interceptorBindings(), "*", null, null, interceptorClasses);
        }
        if (!excludeClass) {
            Interceptors classAnn = beanClass.getAnnotation(Interceptors.class);
            if (classAnn != null) {
                for (Class<?> interceptorClass : classAnn.value()) {
                    interceptorClasses.add(interceptorClass);
                }
            }
            addXmlClassesForScope(effectiveXml.interceptorBindings(), descriptor.ejbName(), null, null, interceptorClasses);
        }
        if (callbackMethod != null) {
            Interceptors methodAnn = callbackMethod.getAnnotation(Interceptors.class);
            if (methodAnn != null) {
                for (Class<?> interceptorClass : methodAnn.value()) {
                    interceptorClasses.add(interceptorClass);
                }
            }
            addXmlClassesForScope(effectiveXml.interceptorBindings(), descriptor.ejbName(), callbackMethod, callbackMethod, interceptorClasses);
        }

        List<InterceptorStep> steps = new ArrayList<>(
                collectMethodSteps(List.copyOf(interceptorClasses), AroundTimeout.class, beanManager));

        for (Method beanAroundTimeout : findAnnotatedMethodsInHierarchy(beanClass, AroundTimeout.class)) {
            steps.add(new InterceptorStep(beanInstance, beanAroundTimeout));
        }

        Object[] params = (callbackMethod != null && callbackMethod.getParameterCount() == 1)
                ? new Object[]{timer}
                : new Object[0];
        ChainedInvocationContext ctx = new ChainedInvocationContext(
                beanInstance, callbackMethod, timer, params, steps, ic -> {
            EjbInvocationContext.setPendingContextData(ic.getContextData());
            try {
                return terminalAction.invoke(ic);
            } finally {
                EjbInvocationContext.consumePendingContextData();
            }
        });
        return ctx.proceed();
    }

    private static List<Class<?>> resolveXmlInterceptorClasses(
            Class<?> beanClass,
            String ejbName,
            Method method,
            EjbJarDescriptor xmlDescriptor) {
        boolean excludeDefault = isExcludeDefault(beanClass, ejbName, method, xmlDescriptor);
        boolean excludeClass = isExcludeClass(beanClass, ejbName, method, xmlDescriptor);

        Set<Class<?>> result = new LinkedHashSet<>();
        if (!excludeDefault) {
            addXmlClassesForScope(xmlDescriptor.interceptorBindings(), "*", null, null, result);
        }
        if (!excludeClass) {
            addXmlClassesForScope(xmlDescriptor.interceptorBindings(), ejbName, null, null, result);
        }
        if (method != null) {
            addXmlClassesForScope(xmlDescriptor.interceptorBindings(), ejbName, method, method, result);
        }
        return List.copyOf(result);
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
                                                            Class<? extends Annotation> annotation,
                                                            BeanManager beanManager) {
        List<InterceptorStep> steps = new ArrayList<>();
        for (Class<?> interceptorClass : interceptorClasses) {
            List<Method> methods = findAnnotatedMethodsInHierarchy(interceptorClass, annotation);
            if (methods.isEmpty()) {
                continue;
            }
            Object instance = instantiateInterceptor(interceptorClass, beanManager);
            for (Method method : methods) {
                steps.add(new InterceptorStep(instance, method));
            }
        }
        return steps;
    }

    private static Object instantiateInterceptor(Class<?> interceptorClass, BeanManager beanManager) {
        if (beanManager != null) {
            Set<Bean<?>> beans = beanManager.getBeans(interceptorClass);
            if (!beans.isEmpty()) {
                Bean<?> bean = beanManager.resolve(beans);
                return beanManager.getReference(bean, interceptorClass, beanManager.createCreationalContext(bean));
            }
        }
        try {
            Constructor<?> ctor = interceptorClass.getDeclaredConstructor();
            ctor.setAccessible(true);
            return ctor.newInstance();
        } catch (Exception ex) {
            throw new EJBException("Failed to instantiate EJB interceptor class " + interceptorClass.getName(), ex);
        }
    }

    private static Class<?> loadClass(String className) {
        ClassLoader cl = Thread.currentThread().getContextClassLoader();
        try {
            return Class.forName(className, false, cl != null ? cl : EjbInterceptorChain.class.getClassLoader());
        } catch (ClassNotFoundException ex) {
            throw new EJBException("Interceptor class not found in ejb-jar.xml: " + className, ex);
        }
    }

    private static List<Method> findAnnotatedMethodsInHierarchy(Class<?> targetClass,
                                                              Class<? extends Annotation> annotation) {
        List<Class<?>> hierarchy = new ArrayList<>();
        for (Class<?> current = targetClass; current != null && current != Object.class; current = current.getSuperclass()) {
            hierarchy.add(0, current);
        }
        List<Method> result = new ArrayList<>();
        for (Class<?> current : hierarchy) {
            for (Method m : current.getDeclaredMethods()) {
                if (!m.isSynthetic() && !m.isBridge() && m.isAnnotationPresent(annotation)) {
                    result.add(m);
                }
            }
        }
        return result;
    }

    public static final class ChainedInvocationContext implements InvocationContext {
        private final Object target;
        private final Method method;
        private final Object timer;
        private Object[] parameters;
        private final Map<String, Object> contextData = new HashMap<>();
        private final List<InterceptorStep> steps;
        private final TerminalAction terminalAction;
        private int index = 0;

        public ChainedInvocationContext(Object target,
                                        Method method,
                                        Object timer,
                                        Object[] parameters,
                                        List<InterceptorStep> steps,
                                        TerminalAction terminalAction) {
            this.target = target;
            this.method = method;
            this.timer = timer;
            this.parameters = parameters != null ? parameters : new Object[0];
            this.steps = steps;
            this.terminalAction = terminalAction;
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
            return null;
        }

        @Override
        public Object[] getParameters() {
            return parameters;
        }

        @Override
        public void setParameters(Object[] params) {
            this.parameters = params != null ? params : new Object[0];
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
                }
            }
            return terminalAction.invoke(this);
        }
    }
}
