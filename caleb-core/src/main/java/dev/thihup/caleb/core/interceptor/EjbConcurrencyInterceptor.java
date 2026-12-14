package dev.thihup.caleb.core.interceptor;

import dev.thihup.caleb.core.cdi.EjbManaged;
import dev.thihup.caleb.core.cdi.EjbRegistry;
import dev.thihup.caleb.core.context.EjbInvocationContext;
import dev.thihup.caleb.core.metadata.EjbBeanDescriptor;
import dev.thihup.caleb.core.metadata.SessionBeanType;
import jakarta.annotation.Priority;
import jakarta.ejb.ConcurrencyManagementType;
import jakarta.ejb.ConcurrentAccessTimeoutException;
import jakarta.ejb.EJBException;
import jakarta.ejb.IllegalLoopbackException;
import jakarta.ejb.LockType;
import jakarta.inject.Inject;
import jakarta.interceptor.AroundInvoke;
import jakarta.interceptor.Interceptor;
import jakarta.interceptor.InvocationContext;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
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
@SuppressWarnings("serial")
public class EjbConcurrencyInterceptor implements java.io.Serializable {

    private static final long serialVersionUID = 1L;

    private final EjbRegistry registry;

    @Inject
    public EjbConcurrencyInterceptor(EjbRegistry registry) {
        this.registry = registry;
    }

    @AroundInvoke
    public Object aroundInvoke(InvocationContext ctx) throws Exception {
        if (EjbInvocationContext.isDispatchingTimeout(ctx.getTarget(), ctx.getMethod())
                || EjbInvocationContext.isDirectSelfCall(ctx.getTarget())) {
            return ctx.proceed();
        }
        Class<?> targetClass = resolveBeanClass(ctx.getTarget().getClass());
        EjbBeanDescriptor invokedDesc = EjbInvocationContext.currentInvokedDescriptor();
        EjbBeanDescriptor descriptor = (invokedDesc != null && invokedDesc.beanClass().equals(targetClass))
                ? invokedDesc
                : registry.findForInstance(ctx.getTarget(), targetClass).orElse(null);

        if (descriptor == null) {
            return ctx.proceed();
        }

        Class<?> invokedView = EjbInvocationContext.currentInvokedView();
        if (invokedView == null) {
            invokedView = (!descriptor.noInterfaceView() && descriptor.localInterfaces().size() == 1)
                    ? descriptor.localInterfaces().get(0)
                    : descriptor.beanClass();
        }

        Method invokedMethod = ctx.getMethod();
        if (invokedView == descriptor.beanClass()
                && invokedMethod != null
                && !Modifier.isPublic(invokedMethod.getModifiers())
                && !descriptor.isTimeoutMethod(invokedMethod)
                && !isContainerCallback(descriptor, invokedMethod)
                && !EjbInvocationContext.isContainerInjection()) {
            throw new EJBException("Non-public method " + invokedMethod.getName()
                    + " cannot be invoked on no-interface view of " + descriptor.ejbName());
        }

        AtomicBoolean cancelFlag = EjbInvocationContext.pendingCancelFlag();
        ctx.getContextData().remove("org.jboss.weld.interceptor.bindings");
        java.util.Map<String, Object> pendingContextData = EjbInvocationContext.pendingContextData();
        if (pendingContextData != null) {
            ctx.getContextData().putAll(pendingContextData);
        }
        EjbInvocationContext.Frame frame = new EjbInvocationContext.Frame(
                descriptor,
                ctx.getTarget(),
                invokedView,
                cancelFlag != null,
                cancelFlag,
                ctx.getContextData(),
                ctx.getMethod()
        );
        return EjbInvocationContext.callWithFrameClearingPending(frame, () -> {
            if (descriptor.type() == SessionBeanType.SINGLETON
                    && descriptor.concurrencyManagement() == ConcurrencyManagementType.CONTAINER) {
                return invokeWithSingletonLock(ctx, descriptor);
            }
            return ctx.proceed();
        });
    }

    private Object invokeWithSingletonLock(InvocationContext ctx, EjbBeanDescriptor descriptor) throws Exception {
        ReentrantReadWriteLock rwLock = registry.getSingletonLock(descriptor.beanClass());
        if (rwLock == null) {
            return ctx.proceed();
        }

        Method method = ctx.getMethod();
        LockType lockType = descriptor.resolveLockType(method);
        if (lockType == LockType.WRITE
                && rwLock.getReadHoldCount() > 0
                && rwLock.getWriteHoldCount() == 0) {
            throw new IllegalLoopbackException("Cannot upgrade @Lock(READ) to @Lock(WRITE) reentrantly on @Singleton "
                    + descriptor.ejbName() + "." + method.getName());
        }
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

    private static boolean isContainerCallback(EjbBeanDescriptor descriptor, Method method) {
        if (method.isAnnotationPresent(jakarta.interceptor.AroundTimeout.class)
                || method.isAnnotationPresent(jakarta.interceptor.AroundInvoke.class)) {
            return true;
        }
        EjbBeanDescriptor.StatefulMetadata sf = descriptor.statefulMetadata();
        if (sf != null) {
            if (method.equals(sf.afterBeginMethod())
                    || method.equals(sf.beforeCompletionMethod())
                    || method.equals(sf.afterCompletionMethod())
                    || sf.prePassivateMethods().contains(method)
                    || sf.postActivateMethods().contains(method)
                    || sf.preDestroyMethods().contains(method)) {
                return true;
            }
        }
        return false;
    }

    private static Class<?> resolveBeanClass(Class<?> candidate) {
        return EjbInvocationContext.resolveBeanClass(candidate);
    }
}
