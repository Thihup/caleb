package dev.thihup.ejb.core.interceptor;

import dev.thihup.ejb.core.cdi.EjbManaged;
import dev.thihup.ejb.core.cdi.EjbRegistry;
import dev.thihup.ejb.core.context.EjbInvocationContext;
import dev.thihup.ejb.core.metadata.EjbBeanDescriptor;
import dev.thihup.ejb.core.metadata.SessionBeanType;
import jakarta.annotation.Priority;
import jakarta.ejb.ConcurrencyManagementType;
import jakarta.ejb.ConcurrentAccessTimeoutException;
import jakarta.ejb.LockType;
import jakarta.inject.Inject;
import jakarta.interceptor.AroundInvoke;
import jakarta.interceptor.Interceptor;
import jakarta.interceptor.InvocationContext;

import java.lang.reflect.Method;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Container-Managed Concurrency interceptor for {@code @Singleton} beans (Spec 4.8.5)
 * and EJB invocation frame binder for {@code SessionContext}.
 */
@EjbManaged
@Interceptor
@Priority(Interceptor.Priority.PLATFORM_BEFORE + 200)
public class EjbConcurrencyInterceptor {

    private final EjbRegistry registry;

    @Inject
    public EjbConcurrencyInterceptor(EjbRegistry registry) {
        this.registry = registry;
    }

    @AroundInvoke
    public Object aroundInvoke(InvocationContext ctx) throws Exception {
        Class<?> targetClass = resolveBeanClass(ctx.getTarget().getClass());
        EjbBeanDescriptor descriptor = registry.findByClass(targetClass).orElse(null);

        if (descriptor == null) {
            return ctx.proceed();
        }

        Class<?> invokedView = EjbInvocationContext.currentInvokedView();
        if (invokedView == null) {
            invokedView = (!descriptor.noInterfaceView() && descriptor.localInterfaces().size() == 1)
                    ? descriptor.localInterfaces().get(0)
                    : descriptor.beanClass();
        }

        AtomicBoolean cancelFlag = EjbInvocationContext.consumePendingCancelFlag();
        java.util.Map<String, Object> pendingContextData = EjbInvocationContext.consumePendingContextData();
        if (pendingContextData != null) {
            ctx.getContextData().putAll(pendingContextData);
        }
        EjbInvocationContext.push(new EjbInvocationContext.Frame(
                descriptor,
                ctx.getTarget(),
                invokedView,
                cancelFlag != null,
                cancelFlag,
                ctx.getContextData(),
                ctx.getMethod()
        ));
        try {
            if (descriptor.type() == SessionBeanType.SINGLETON
                    && descriptor.concurrencyManagement() == ConcurrencyManagementType.CONTAINER) {
                return invokeWithSingletonLock(ctx, descriptor);
            }
            return ctx.proceed();
        } finally {
            EjbInvocationContext.pop();
        }
    }

    private Object invokeWithSingletonLock(InvocationContext ctx, EjbBeanDescriptor descriptor) throws Exception {
        ReentrantReadWriteLock rwLock = registry.getSingletonLock(descriptor.beanClass());
        if (rwLock == null) {
            return ctx.proceed();
        }

        Method method = ctx.getMethod();
        LockType lockType = descriptor.resolveLockType(method);
        Lock lock = lockType == LockType.READ ? rwLock.readLock() : rwLock.writeLock();
        long timeoutNanos = descriptor.resolveAccessTimeoutNanos(method);

        boolean acquired;
        if (timeoutNanos < 0) {
            lock.lock();
            acquired = true;
        } else if (timeoutNanos == 0) {
            acquired = lock.tryLock();
            if (!acquired) {
                throw new ConcurrentAccessTimeoutException("Concurrent access denied (@AccessTimeout(0)) on @Singleton "
                        + descriptor.ejbName() + " for method " + method.getName());
            }
        } else {
            try {
                acquired = lock.tryLock(timeoutNanos, TimeUnit.NANOSECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new ConcurrentAccessTimeoutException("Interrupted while waiting for lock on @Singleton "
                        + descriptor.ejbName());
            }
            if (!acquired) {
                throw new ConcurrentAccessTimeoutException("Timed out waiting for " + lockType
                        + " lock on @Singleton " + descriptor.ejbName() + "." + method.getName());
            }
        }

        try {
            return ctx.proceed();
        } finally {
            if (acquired) {
                lock.unlock();
            }
        }
    }

    private static Class<?> resolveBeanClass(Class<?> candidate) {
        Class<?> current = candidate;
        while (current != null && current.getName().contains("$Proxy$")) {
            current = current.getSuperclass();
        }
        return current != null ? current : candidate;
    }
}
