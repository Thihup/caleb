package dev.thihup.caleb.core.cdi;

import dev.thihup.caleb.core.context.EjbInvocationContext;
import dev.thihup.caleb.core.metadata.EjbBeanDescriptor;
import dev.thihup.caleb.core.metadata.SessionBeanType;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Objects;

/**
 * Wraps an EJB bean reference with a dynamic JDK proxy for interface business views so
 * {@code SessionContext.getInvokedBusinessInterface()} accurately observes the invoked view,
 * non-implemented {@code @Local} interfaces dispatch cleanly, and EJB {@code equals}/{@code hashCode}
 * follow Jakarta Enterprise Beans semantics.
 */
public final class EjbViewProxy {

    private EjbViewProxy() {
    }

    public static <T> T wrapIfInterface(Class<T> viewClass, Object target) {
        return wrapIfInterface(null, viewClass, target);
    }

    public static <T> T wrapIfInterface(EjbBeanDescriptor descriptor, Class<T> viewClass, Object target) {
        if (target == null) {
            return null;
        }
        if (!viewClass.isInterface()) {
            return viewClass.cast(target);
        }
        Object proxy = Proxy.newProxyInstance(
                viewClass.getClassLoader(),
                new Class<?>[]{viewClass},
                new ViewInvocationHandler(descriptor, viewClass, target)
        );
        return viewClass.cast(proxy);
    }

    private record ViewInvocationHandler(
            EjbBeanDescriptor descriptor,
            Class<?> viewClass,
            Object target
    ) implements InvocationHandler {

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if (method.getDeclaringClass() == Object.class) {
                return handleObjectMethod(proxy, method, args);
            }
            EjbInvocationContext.pushInvokedView(viewClass);
            if (descriptor != null) {
                EjbInvocationContext.pushInvokedDescriptor(descriptor);
            }
            try {
                Method targetMethod = resolveTargetMethod(method);
                return targetMethod.invoke(target, args);
            } catch (InvocationTargetException ex) {
                Throwable cause = ex.getCause();
                throw cause != null ? cause : ex;
            } finally {
                if (descriptor != null) {
                    EjbInvocationContext.popInvokedDescriptor();
                }
                EjbInvocationContext.popInvokedView();
            }
        }

        private Method resolveTargetMethod(Method method) throws NoSuchMethodException {
            if (method.getDeclaringClass().isInstance(target)) {
                return method;
            }
            return target.getClass().getMethod(method.getName(), method.getParameterTypes());
        }

        private Object handleObjectMethod(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if ("equals".equals(name) && method.getParameterCount() == 1) {
                return proxyEquals(proxy, args[0]);
            }
            if ("hashCode".equals(name) && method.getParameterCount() == 0) {
                return proxyHashCode();
            }
            if ("toString".equals(name) && method.getParameterCount() == 0) {
                String beanName = descriptor != null ? descriptor.ejbName() : target.getClass().getSimpleName();
                return "EjbViewProxy[" + beanName + "!" + viewClass.getName() + "]";
            }
            return method.invoke(target, args);
        }

        private boolean proxyEquals(Object proxy, Object other) {
            if (proxy == other) {
                return true;
            }
            if (other == null || !Proxy.isProxyClass(other.getClass())) {
                return false;
            }
            if (!(Proxy.getInvocationHandler(other) instanceof ViewInvocationHandler otherHandler)) {
                return false;
            }
            if (!viewClass.equals(otherHandler.viewClass)) {
                return false;
            }
            if (descriptor != null && otherHandler.descriptor != null
                    && descriptor.type() != SessionBeanType.STATEFUL
                    && otherHandler.descriptor.type() != SessionBeanType.STATEFUL) {
                return descriptor.beanClass().equals(otherHandler.descriptor.beanClass())
                        && descriptor.ejbName().equals(otherHandler.descriptor.ejbName());
            }
            return target == otherHandler.target || Objects.equals(target, otherHandler.target);
        }

        private int proxyHashCode() {
            if (descriptor != null && descriptor.type() != SessionBeanType.STATEFUL) {
                return Objects.hash(descriptor.beanClass(), descriptor.ejbName(), viewClass);
            }
            return Objects.hash(viewClass, System.identityHashCode(target));
        }
    }
}
