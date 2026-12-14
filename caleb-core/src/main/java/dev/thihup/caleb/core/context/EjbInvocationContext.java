package dev.thihup.caleb.core.context;

import dev.thihup.caleb.core.metadata.EjbBeanDescriptor;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Lexically scoped invocation context tracking active EJB invocations for {@code SessionContext}
 * using {@link ScopedVal} (Java 17 backport of Java 25 {@code java.lang.ScopedValue}).
 */
public final class EjbInvocationContext {

    private static final ScopedVal<Frame> CURRENT_FRAME = ScopedVal.newInstance();
    private static final ScopedVal<InvokedTarget> INVOKED_TARGET = ScopedVal.newInstance();
    private static final ScopedVal<PendingInvocation> PENDING_INVOCATION = ScopedVal.newInstance();
    private static final ScopedVal<Boolean> CONTAINER_INJECTION = ScopedVal.newInstance();
    private static final ScopedVal<TimeoutDispatch> TIMEOUT_DISPATCH = ScopedVal.newInstance();

    private static final StackWalker STACK_WALKER =
            StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    private record InvokedTarget(Class<?> view, EjbBeanDescriptor descriptor) {
    }

    private record PendingInvocation(AtomicBoolean cancelFlag, Map<String, Object> contextData) {
    }

    public record TimeoutDispatch(Object target, Method method) {
    }

    private EjbInvocationContext() {
    }

    public static <R, X extends Throwable> R callWithTimeoutDispatch(Object target,
                                                                     Method method,
                                                                     ScopedVal.CallableOp<? extends R, X> op) throws X {
        TimeoutDispatch dispatch = (target != null && method != null) ? new TimeoutDispatch(target, method) : null;
        return ScopedVal.where(TIMEOUT_DISPATCH, dispatch).call(op);
    }

    public static boolean isDispatchingTimeout(Object target, Method method) {
        TimeoutDispatch dispatch = TIMEOUT_DISPATCH.orElse(null);
        return dispatch != null && dispatch.target() == target && dispatch.method().equals(method);
    }

    /**
     * Returns {@code true} if the current Weld subclass interception is a direct Java
     * {@code this.method()} self-invocation from inside the same bean instance rather than
     * an EJB client-view invocation (through a client proxy or {@code EjbViewProxy}).
     */
    public static boolean isDirectSelfCall(Object target) {
        if (target == null) {
            return false;
        }
        Frame current = current();
        Class<?> beanClass = (current != null && current.target() == target)
                ? current.descriptor().beanClass()
                : resolveBeanClass(target.getClass());
        return STACK_WALKER.walk(frames -> {
            var it = frames.iterator();
            boolean sawProxySubclass = false;
            while (it.hasNext()) {
                Class<?> cls = it.next().getDeclaringClass();
                String name = cls.getName();
                if (!sawProxySubclass) {
                    if (name.contains("$Proxy$_$$_WeldSubclass")) {
                        sawProxySubclass = true;
                    }
                    continue;
                }
                if (isCdiProxyClassName(name)) {
                    return false;
                }
                return cls.isAssignableFrom(beanClass);
            }
            return false;
        });
    }

    /**
     * Resolves the underlying bean implementation class from a CDI proxy class
     * (Weld {@code $Proxy$}, OpenWebBeans {@code $$Owb*}, etc.).
     */
    public static Class<?> resolveBeanClass(Class<?> cls) {
        Class<?> current = cls;
        while (current != null && isCdiProxyClassName(current.getName())) {
            current = current.getSuperclass();
        }
        return current != null ? current : cls;
    }

    /**
     * Unwraps CDI container interceptor proxies (such as OpenWebBeans {@code OwbInterceptorProxy})
     * so field/setter injection, stateful instance tracking, and lifecycle callbacks operate on
     * the real bean instance.
     */
    @SuppressWarnings("unchecked")
    public static <T> T unwrapProxyInstance(T instance) {
        if (instance == null) {
            return null;
        }
        try {
            java.lang.reflect.Field proxiedField = instance.getClass().getDeclaredField("owbIntDecProxiedInstance");
            proxiedField.setAccessible(true);
            Object unwrapped = proxiedField.get(instance);
            if (unwrapped != null) {
                return (T) unwrapped;
            }
        } catch (NoSuchFieldException | IllegalAccessException ignored) {
            // Not an OpenWebBeans interceptor proxy
        }
        return instance;
    }

    private static boolean isCdiProxyClassName(String name) {
        return name.contains("$Proxy$") || name.contains("$$Owb");
    }

    public static <R, X extends Throwable> R callWithView(Class<?> viewInterface,
                                                          EjbBeanDescriptor descriptor,
                                                          ScopedVal.CallableOp<? extends R, X> op) throws X {
        EjbBeanDescriptor effectiveDescriptor = descriptor != null ? descriptor : currentInvokedDescriptor();
        return ScopedVal.where(INVOKED_TARGET, new InvokedTarget(viewInterface, effectiveDescriptor)).call(op);
    }

    public static <R, X extends Throwable> R callInAsyncScope(Class<?> viewInterface,
                                                              EjbBeanDescriptor descriptor,
                                                              AtomicBoolean cancelFlag,
                                                              ScopedVal.CallableOp<? extends R, X> op) throws X {
        PendingInvocation pending = cancelFlag != null ? new PendingInvocation(cancelFlag, null) : null;
        ScopedVal.Carrier carrier = ScopedVal.where(PENDING_INVOCATION, pending);
        if (viewInterface != null || descriptor != null) {
            carrier = carrier.where(INVOKED_TARGET, new InvokedTarget(viewInterface, descriptor));
        }
        return carrier.call(op);
    }

    public static EjbBeanDescriptor currentInvokedDescriptor() {
        InvokedTarget target = INVOKED_TARGET.orElse(null);
        return target != null ? target.descriptor() : null;
    }

    public static Class<?> currentInvokedView() {
        InvokedTarget target = INVOKED_TARGET.orElse(null);
        return target != null ? target.view() : null;
    }

    public static boolean isContainerInjection() {
        return Boolean.TRUE.equals(CONTAINER_INJECTION.orElse(Boolean.FALSE));
    }

    public static void runInContainerInjection(Runnable action) {
        ScopedVal.where(CONTAINER_INJECTION, Boolean.TRUE).run(action);
    }

    public static <R, X extends Throwable> R callWithFrame(Frame frame,
                                                           ScopedVal.CallableOp<? extends R, X> op) throws X {
        return ScopedVal.where(CURRENT_FRAME, frame).call(op);
    }

    public static void runWithFrame(Frame frame, Runnable action) {
        ScopedVal.where(CURRENT_FRAME, frame).run(action);
    }

    /**
     * Binds {@code frame} for the duration of {@code op} while clearing any pending async
     * cancel flag and timeout context data so nested EJB invocations do not inherit them.
     */
    public static <R, X extends Throwable> R callWithFrameClearingPending(
            Frame frame, ScopedVal.CallableOp<? extends R, X> op) throws X {
        ScopedVal.Carrier carrier = ScopedVal.where(CURRENT_FRAME, frame);
        if (PENDING_INVOCATION.orElse(null) != null) {
            carrier = carrier.where(PENDING_INVOCATION, null);
        }
        return carrier.call(op);
    }

    public static Frame current() {
        return CURRENT_FRAME.orElse(null);
    }

    public static AtomicBoolean pendingCancelFlag() {
        PendingInvocation pending = PENDING_INVOCATION.orElse(null);
        return pending != null ? pending.cancelFlag() : null;
    }

    public static Map<String, Object> pendingContextData() {
        PendingInvocation pending = PENDING_INVOCATION.orElse(null);
        return pending != null ? pending.contextData() : null;
    }

    public static <R, X extends Throwable> R callWithPendingContextData(
            Map<String, Object> contextData, ScopedVal.CallableOp<? extends R, X> op) throws X {
        PendingInvocation effective = (contextData == null || contextData.isEmpty())
                ? null
                : new PendingInvocation(null, contextData);
        return ScopedVal.where(PENDING_INVOCATION, effective).call(op);
    }

    public record Frame(
            EjbBeanDescriptor descriptor,
            Object target,
            Class<?> invokedBusinessInterface,
            boolean asyncInvocation,
            AtomicBoolean cancelCalled,
            Map<String, Object> contextData,
            Method invokedMethod,
            boolean timeoutInvocation,
            boolean lifecycleCallback) {

        public Frame {
            cancelCalled = cancelCalled != null ? cancelCalled : new AtomicBoolean(false);
            contextData = contextData != null ? contextData : new HashMap<>();
        }

        public Frame(EjbBeanDescriptor descriptor,
                     Object target,
                     Class<?> invokedBusinessInterface,
                     boolean asyncInvocation,
                     AtomicBoolean cancelCalled,
                     Map<String, Object> contextData) {
            this(descriptor, target, invokedBusinessInterface, asyncInvocation, cancelCalled, contextData, null, false, false);
        }

        public Frame(EjbBeanDescriptor descriptor,
                     Object target,
                     Class<?> invokedBusinessInterface,
                     boolean asyncInvocation,
                     AtomicBoolean cancelCalled,
                     Map<String, Object> contextData,
                     Method invokedMethod) {
            this(descriptor, target, invokedBusinessInterface, asyncInvocation, cancelCalled, contextData, invokedMethod, false, false);
        }

        public Frame(EjbBeanDescriptor descriptor,
                     Object target,
                     Class<?> invokedBusinessInterface,
                     boolean asyncInvocation,
                     AtomicBoolean cancelCalled,
                     Map<String, Object> contextData,
                     Method invokedMethod,
                     boolean timeoutInvocation) {
            this(descriptor, target, invokedBusinessInterface, asyncInvocation, cancelCalled, contextData, invokedMethod, timeoutInvocation, false);
        }
    }
}
