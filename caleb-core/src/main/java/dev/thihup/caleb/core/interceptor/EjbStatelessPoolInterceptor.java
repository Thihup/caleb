package dev.thihup.caleb.core.interceptor;

import dev.thihup.caleb.core.cdi.EjbManaged;
import dev.thihup.caleb.core.cdi.EjbRegistry;
import dev.thihup.caleb.core.context.EjbInvocationContext;
import dev.thihup.caleb.core.metadata.EjbBeanDescriptor;
import dev.thihup.caleb.core.metadata.SessionBeanType;
import dev.thihup.caleb.core.stateless.StatelessInstanceManager;
import dev.thihup.caleb.spi.StatelessPoolProvider.PooledInstance;
import jakarta.annotation.Priority;
import jakarta.enterprise.inject.spi.BeanManager;
import jakarta.inject.Inject;
import jakarta.interceptor.AroundInvoke;
import jakarta.interceptor.Interceptor;
import jakarta.interceptor.InvocationContext;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Enforces single-threaded-per-instance {@code @Stateless} session bean pooling
 * (Jakarta Enterprise Beans 4.0 §4.7 &amp; §14.3.1).
 *
 * <p>Runs after {@link EjbAsyncInterceptor} (so queued async tasks do not hold pool slots)
 * and before security, concurrency, transaction, and XML interceptors.</p>
 */
@EjbManaged
@Interceptor
@Priority(Interceptor.Priority.PLATFORM_BEFORE + 192)
@SuppressWarnings("serial")
public class EjbStatelessPoolInterceptor implements java.io.Serializable {

    private static final long serialVersionUID = 1L;

    private final EjbRegistry registry;
    private final StatelessInstanceManager statelessManager;
    private final BeanManager beanManager;

    @Inject
    public EjbStatelessPoolInterceptor(EjbRegistry registry,
                                       StatelessInstanceManager statelessManager,
                                       BeanManager beanManager) {
        this.registry = registry;
        this.statelessManager = statelessManager;
        this.beanManager = beanManager;
    }

    @AroundInvoke
    public Object aroundInvoke(InvocationContext ctx) throws Exception {
        Object target = ctx.getTarget();
        if (target == null
                || EjbInvocationContext.isDispatchingTimeout(target, ctx.getMethod())
                || EjbInvocationContext.isDirectSelfCall(target)) {
            return ctx.proceed();
        }
        if (StatelessInstanceManager.isPooledDispatchTarget(target)) {
            return StatelessInstanceManager.callClearingPooledDispatchTarget(ctx::proceed);
        }

        Class<?> targetClass = EjbInvocationContext.resolveBeanClass(target.getClass());
        EjbBeanDescriptor invokedDesc = EjbInvocationContext.currentInvokedDescriptor();
        EjbBeanDescriptor descriptor = (invokedDesc != null && invokedDesc.beanClass().equals(targetClass))
                ? invokedDesc
                : registry.findForInstance(target, targetClass).orElse(null);

        if (descriptor == null || descriptor.type() != SessionBeanType.STATELESS) {
            return ctx.proceed();
        }

        PooledInstance<Object> leased = statelessManager.borrow(descriptor, target, beanManager);
        AtomicBoolean systemException = new AtomicBoolean(false);
        try {
            return StatelessInstanceManager.callWithSystemExceptionMarker(systemException, () -> {
                Object leasedTarget = leased.instance();
                Object unwrappedTarget = EjbInvocationContext.unwrapProxyInstance(target);
                Object unwrappedLeased = EjbInvocationContext.unwrapProxyInstance(leasedTarget);
                if (leasedTarget == target || unwrappedLeased == unwrappedTarget) {
                    return ctx.proceed();
                }
                return invokeOnPooledInstance(leasedTarget, ctx.getMethod(), ctx.getParameters());
            });
        } finally {
            if (systemException.get()) {
                statelessManager.discard(descriptor, leased);
            } else {
                statelessManager.release(descriptor, leased);
            }
        }
    }

    private static Object invokeOnPooledInstance(Object pooledInstance, Method method, Object[] args) throws Exception {
        return StatelessInstanceManager.callWithPooledDispatchTarget(pooledInstance, () -> {
            try {
                Method resolved = resolveMethod(pooledInstance, method);
                if (!resolved.canAccess(pooledInstance)) {
                    resolved.setAccessible(true);
                }
                return resolved.invoke(pooledInstance, args);
            } catch (InvocationTargetException ex) {
                Throwable cause = ex.getCause();
                if (cause instanceof Exception e) {
                    throw e;
                }
                if (cause instanceof Error err) {
                    throw err;
                }
                throw new RuntimeException(cause);
            }
        });
    }

    private static Method resolveMethod(Object instance, Method method) throws NoSuchMethodException {
        if (method.getDeclaringClass().isInstance(instance)) {
            return method;
        }
        try {
            return instance.getClass().getMethod(method.getName(), method.getParameterTypes());
        } catch (NoSuchMethodException ignored) {
            for (Class<?> c = instance.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                try {
                    return c.getDeclaredMethod(method.getName(), method.getParameterTypes());
                } catch (NoSuchMethodException ignoredInner) {
                    // Continue searching superclass hierarchy
                }
            }
            throw new NoSuchMethodException(instance.getClass().getName() + "." + method.getName());
        }
    }
}
