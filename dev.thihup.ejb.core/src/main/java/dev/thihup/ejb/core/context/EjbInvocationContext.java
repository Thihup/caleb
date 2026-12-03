package dev.thihup.ejb.core.context;

import dev.thihup.ejb.core.metadata.EjbBeanDescriptor;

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

    private EjbInvocationContext() {
    }

    public static final class Frame {
        private final EjbBeanDescriptor descriptor;
        private final Object target;
        private final Class<?> invokedBusinessInterface;
        private final AtomicBoolean cancelCalled;
        private final Map<String, Object> contextData;

        public Frame(EjbBeanDescriptor descriptor,
                     Object target,
                     Class<?> invokedBusinessInterface,
                     AtomicBoolean cancelCalled,
                     Map<String, Object> contextData) {
            this.descriptor = descriptor;
            this.target = target;
            this.invokedBusinessInterface = invokedBusinessInterface;
            this.cancelCalled = cancelCalled != null ? cancelCalled : new AtomicBoolean(false);
            this.contextData = contextData != null ? contextData : new HashMap<>();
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
}
