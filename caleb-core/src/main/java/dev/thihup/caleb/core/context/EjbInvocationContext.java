package dev.thihup.caleb.core.context;

import dev.thihup.caleb.core.metadata.EjbBeanDescriptor;

import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Thread-local invocation frame tracking active EJB invocations for {@code SessionContext}.
 */
public final class EjbInvocationContext {

    private static final ThreadLocal<Deque<Frame>> STACK = ThreadLocal.withInitial(ArrayDeque::new);
    private static final ThreadLocal<Deque<Class<?>>> INVOKED_VIEW_STACK = ThreadLocal.withInitial(ArrayDeque::new);
    private static final ThreadLocal<AtomicBoolean> PENDING_CANCEL_FLAG = new ThreadLocal<>();
    private static final ThreadLocal<Map<String, Object>> PENDING_CONTEXT_DATA = new ThreadLocal<>();

    private static final ThreadLocal<Boolean> CONTAINER_INJECTION = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private static final ThreadLocal<Deque<EjbBeanDescriptor>> INVOKED_DESCRIPTORS =
            ThreadLocal.withInitial(ArrayDeque::new);
    private static final ThreadLocal<TimeoutDispatch> TIMEOUT_DISPATCH = new ThreadLocal<>();
    private static final StackWalker STACK_WALKER =
            StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    public record TimeoutDispatch(Object target, Method method) {
    }

    private EjbInvocationContext() {
    }

    public static void setTimeoutDispatch(Object target, Method method) {
        if (target == null || method == null) {
            TIMEOUT_DISPATCH.remove();
        } else {
            TIMEOUT_DISPATCH.set(new TimeoutDispatch(target, method));
        }
    }

    public static TimeoutDispatch getTimeoutDispatch() {
        return TIMEOUT_DISPATCH.get();
    }

    public static void restoreTimeoutDispatch(TimeoutDispatch previous) {
        if (previous == null) {
            TIMEOUT_DISPATCH.remove();
        } else {
            TIMEOUT_DISPATCH.set(previous);
        }
    }

    public static void clearTimeoutDispatch() {
        TIMEOUT_DISPATCH.remove();
    }

    public static boolean isDispatchingTimeout(Object target, Method method) {
        TimeoutDispatch dispatch = TIMEOUT_DISPATCH.get();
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

    public static void pushInvokedDescriptor(EjbBeanDescriptor descriptor) {
        if (descriptor != null) {
            INVOKED_DESCRIPTORS.get().push(descriptor);
        }
    }

    public static void popInvokedDescriptor() {
        Deque<EjbBeanDescriptor> stack = INVOKED_DESCRIPTORS.get();
        if (!stack.isEmpty()) {
            stack.pop();
        }
        if (stack.isEmpty()) {
            INVOKED_DESCRIPTORS.remove();
        }
    }

    public static EjbBeanDescriptor currentInvokedDescriptor() {
        Deque<EjbBeanDescriptor> stack = INVOKED_DESCRIPTORS.get();
        return stack.isEmpty() ? null : stack.peek();
    }

    public static boolean isContainerInjection() {
        return Boolean.TRUE.equals(CONTAINER_INJECTION.get());
    }

    public static void setContainerInjection(boolean active) {
        if (active) {
            CONTAINER_INJECTION.set(Boolean.TRUE);
        } else {
            CONTAINER_INJECTION.remove();
        }
    }

    public static final class Frame {
        private final EjbBeanDescriptor descriptor;
        private final Object target;
        private final Class<?> invokedBusinessInterface;
        private final boolean asyncInvocation;
        private final AtomicBoolean cancelCalled;
        private final Map<String, Object> contextData;
        private final Method invokedMethod;
        private final boolean timeoutInvocation;
        private final boolean lifecycleCallback;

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

        public Frame(EjbBeanDescriptor descriptor,
                     Object target,
                     Class<?> invokedBusinessInterface,
                     boolean asyncInvocation,
                     AtomicBoolean cancelCalled,
                     Map<String, Object> contextData,
                     Method invokedMethod,
                     boolean timeoutInvocation,
                     boolean lifecycleCallback) {
            this.descriptor = descriptor;
            this.target = target;
            this.invokedBusinessInterface = invokedBusinessInterface;
            this.asyncInvocation = asyncInvocation;
            this.cancelCalled = cancelCalled != null ? cancelCalled : new AtomicBoolean(false);
            this.contextData = contextData != null ? contextData : new HashMap<>();
            this.invokedMethod = invokedMethod;
            this.timeoutInvocation = timeoutInvocation;
            this.lifecycleCallback = lifecycleCallback;
        }

        public boolean lifecycleCallback() {
            return lifecycleCallback;
        }

        public Method invokedMethod() {
            return invokedMethod;
        }

        public boolean timeoutInvocation() {
            return timeoutInvocation;
        }

        public EjbBeanDescriptor descriptor() {
            return descriptor;
        }

        public Object target() {
            return target;
        }

        public Class<?> invokedBusinessInterface() {
            return invokedBusinessInterface;
        }

        public boolean asyncInvocation() {
            return asyncInvocation;
        }

        public AtomicBoolean cancelCalled() {
            return cancelCalled;
        }

        public Map<String, Object> contextData() {
            return contextData;
        }
    }

    public static void push(Frame frame) {
        STACK.get().push(frame);
    }

    public static void pop() {
        Deque<Frame> stack = STACK.get();
        if (!stack.isEmpty()) {
            stack.pop();
        }
        if (stack.isEmpty()) {
            STACK.remove();
        }
    }

    public static Frame current() {
        Deque<Frame> stack = STACK.get();
        Frame top = stack.peek();
        if (top == null) {
            STACK.remove();
        }
        return top;
    }

    public static void pushInvokedView(Class<?> viewInterface) {
        INVOKED_VIEW_STACK.get().push(viewInterface);
    }

    public static void popInvokedView() {
        Deque<Class<?>> stack = INVOKED_VIEW_STACK.get();
        if (!stack.isEmpty()) {
            stack.pop();
        }
        if (stack.isEmpty()) {
            INVOKED_VIEW_STACK.remove();
        }
    }

    public static Class<?> currentInvokedView() {
        Deque<Class<?>> stack = INVOKED_VIEW_STACK.get();
        Class<?> top = stack.peek();
        if (top == null) {
            INVOKED_VIEW_STACK.remove();
        }
        return top;
    }

    public static void setPendingCancelFlag(AtomicBoolean cancelFlag) {
        if (cancelFlag == null) {
            PENDING_CANCEL_FLAG.remove();
        } else {
            PENDING_CANCEL_FLAG.set(cancelFlag);
        }
    }

    public static AtomicBoolean consumePendingCancelFlag() {
        AtomicBoolean flag = PENDING_CANCEL_FLAG.get();
        if (flag != null) {
            PENDING_CANCEL_FLAG.remove();
        }
        return flag;
    }

    public static void setPendingContextData(Map<String, Object> contextData) {
        if (contextData == null || contextData.isEmpty()) {
            PENDING_CONTEXT_DATA.remove();
        } else {
            PENDING_CONTEXT_DATA.set(contextData);
        }
    }

    public static Map<String, Object> consumePendingContextData() {
        Map<String, Object> data = PENDING_CONTEXT_DATA.get();
        if (data != null) {
            PENDING_CONTEXT_DATA.remove();
        }
        return data;
    }
}
