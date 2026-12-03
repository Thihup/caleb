package dev.thihup.ejb.core.cdi;

import dev.thihup.ejb.core.context.EjbInvocationContext;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;

/**
 * Wraps an EJB bean reference with a dynamic JDK proxy for interface business views so
 * {@code SessionContext.getInvokedBusinessInterface()} accurately observes the invoked view.
 */
public final class EjbViewProxy {

    private EjbViewProxy() {
    }

    public static <T> T wrapIfInterface(Class<T> viewClass, Object target) {
        if (target == null) {
            return null;
        }
        if (!viewClass.isInterface()) {
            return viewClass.cast(target);
        }
        Object proxy = Proxy.newProxyInstance(
                viewClass.getClassLoader(),
                new Class<?>[]{viewClass},
                (p, method, args) -> {
                    if (method.getDeclaringClass() == Object.class) {
                        return method.invoke(target, args);
                    }
                    EjbInvocationContext.pushInvokedView(viewClass);
                    try {
                        return method.invoke(target, args);
                    } catch (InvocationTargetException ex) {
                        Throwable cause = ex.getCause();
                        throw cause != null ? cause : ex;
                    } finally {
                        EjbInvocationContext.popInvokedView();
                    }
                }
        );
        return viewClass.cast(proxy);
    }
}
