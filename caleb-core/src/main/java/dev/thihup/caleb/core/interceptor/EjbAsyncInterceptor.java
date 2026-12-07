package dev.thihup.caleb.core.interceptor;

import dev.thihup.caleb.core.cdi.EjbManaged;
import dev.thihup.caleb.core.cdi.EjbRegistry;
import dev.thihup.caleb.core.context.EjbInvocationContext;
import dev.thihup.caleb.core.metadata.EjbBeanDescriptor;
import dev.thihup.caleb.spi.AsyncExecutorProvider;
import dev.thihup.caleb.spi.SecurityContextProvider;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.control.RequestContextController;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import jakarta.interceptor.AroundInvoke;
import jakarta.interceptor.Interceptor;
import jakarta.interceptor.InvocationContext;

import java.lang.reflect.Method;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * Dispatches local {@code @Asynchronous} EJB invocations onto the configured {@link AsyncExecutorProvider},
 * propagating caller security identity and activating a synthetic CDI {@code RequestScoped} context
 * without propagating the caller transaction (Spec 4.5).
 */
@EjbManaged
@Interceptor
@Priority(Interceptor.Priority.PLATFORM_BEFORE + 190)
@SuppressWarnings("serial")
public class EjbAsyncInterceptor implements java.io.Serializable {

    private static final long serialVersionUID = 1L;

    private final EjbRegistry registry;
    private final AsyncExecutorProvider asyncExecutorProvider;
    private final SecurityContextProvider securityContextProvider;
    private final Instance<RequestContextController> requestContextControllers;

    @Inject
    public EjbAsyncInterceptor(EjbRegistry registry,
                               AsyncExecutorProvider asyncExecutorProvider,
                               SecurityContextProvider securityContextProvider,
                               Instance<RequestContextController> requestContextControllers) {
        this.registry = registry;
        this.asyncExecutorProvider = asyncExecutorProvider;
        this.securityContextProvider = securityContextProvider;
        this.requestContextControllers = requestContextControllers;
    }

    @AroundInvoke
    public Object aroundInvoke(InvocationContext ctx) throws Exception {
        if (EjbInvocationContext.isDispatchingTimeout(ctx.getTarget(), ctx.getMethod())
                || EjbInvocationContext.isDirectSelfCall(ctx.getTarget())
                || dev.thihup.caleb.core.stateless.StatelessInstanceManager.isPooledDispatchTarget(ctx.getTarget())) {
            return ctx.proceed();
        }
        Class<?> targetClass = resolveBeanClass(ctx.getTarget().getClass());
        EjbBeanDescriptor descriptor = registry.findByClass(targetClass).orElse(null);
        Method method = ctx.getMethod();

        if (descriptor == null || !descriptor.isAsynchronous(method)) {
            return ctx.proceed();
        }
        EjbInvocationContext.Frame currentFrame = EjbInvocationContext.current();
        if (currentFrame != null && currentFrame.target() == ctx.getTarget() && currentFrame.asyncInvocation()) {
            return ctx.proceed();
        }

        Supplier<AutoCloseable> securitySnapshot = securityContextProvider.captureContext();
        Class<?> capturedView = EjbInvocationContext.currentInvokedView();
        EjbBeanDescriptor capturedDescriptor = EjbInvocationContext.currentInvokedDescriptor();
        AtomicBoolean cancelFlag = new AtomicBoolean(false);
        AtomicBoolean started = new AtomicBoolean(false);

        Callable<Object> task = () -> {
            started.set(true);
            RequestContextController controller = requestContextControllers.isResolvable()
                    ? requestContextControllers.get()
                    : null;
            boolean activated = controller != null && controller.activate();
            AutoCloseable secScope = securitySnapshot.get();
            if (capturedView != null) {
                EjbInvocationContext.pushInvokedView(capturedView);
            }
            if (capturedDescriptor != null) {
                EjbInvocationContext.pushInvokedDescriptor(capturedDescriptor);
            }
            try {
                EjbInvocationContext.setPendingCancelFlag(cancelFlag);
                try {
                    Object rawResult = ctx.proceed();
                    if (rawResult instanceof Future<?> futureResult) {
                        return futureResult.get();
                    }
                    return rawResult;
                } finally {
                    EjbInvocationContext.consumePendingCancelFlag();
                }
            } finally {
                if (capturedDescriptor != null) {
                    EjbInvocationContext.popInvokedDescriptor();
                }
                if (capturedView != null) {
                    EjbInvocationContext.popInvokedView();
                }
                try {
                    secScope.close();
                } finally {
                    if (activated) {
                        controller.deactivate();
                    }
                }
            }
        };

        if (method.getReturnType() == void.class) {
            asyncExecutorProvider.getExecutorService().submit(task);
            return null;
        }

        Future<Object> delegateFuture = asyncExecutorProvider.getExecutorService().submit(task);
        return new CancellableFuture(delegateFuture, cancelFlag, started);
    }

    private static Class<?> resolveBeanClass(Class<?> candidate) {
        return EjbInvocationContext.resolveBeanClass(candidate);
    }

    private static final class CancellableFuture implements Future<Object> {
        private final Future<Object> delegate;
        private final AtomicBoolean cancelFlag;
        private final AtomicBoolean started;

        private CancellableFuture(Future<Object> delegate, AtomicBoolean cancelFlag, AtomicBoolean started) {
            this.delegate = delegate;
            this.cancelFlag = cancelFlag;
            this.started = started;
        }

        @Override
        public boolean cancel(boolean mayInterruptIfRunning) {
            if (delegate.isDone()) {
                return false;
            }
            if (!started.get() && delegate.cancel(false)) {
                return true;
            }
            if (mayInterruptIfRunning) {
                cancelFlag.set(true);
            }
            return false;
        }

        @Override
        public boolean isCancelled() {
            return delegate.isCancelled();
        }

        @Override
        public boolean isDone() {
            return delegate.isDone();
        }

        @Override
        public Object get() throws InterruptedException, ExecutionException {
            return delegate.get();
        }

        @Override
        public Object get(long timeout, TimeUnit unit)
                throws InterruptedException, ExecutionException, TimeoutException {
            return delegate.get(timeout, unit);
        }
    }
}
