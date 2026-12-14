package dev.thihup.caleb.core.context;

import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Java 17 backport mirroring the finalized Java 25 {@code java.lang.ScopedValue} API (JEP 506).
 *
 * <p>Provides immutable, lexically scoped per-thread bindings with automatic nested rebinding
 * and guaranteed cleanup on scope exit (eliminating manual {@code ThreadLocal<Deque<...>>}
 * push/pop management and leak risks). When the project baseline moves to Java 25+, callers can
 * switch directly to {@code java.lang.ScopedValue} as a drop-in replacement.</p>
 *
 * @param <T> the type of the scoped value
 */
public final class ScopedVal<T> {

    private static final Object NULL_SENTINEL = new Object();

    private final ThreadLocal<Object> storage = new ThreadLocal<>();

    private ScopedVal() {
    }

    /**
     * Creates a new unbound {@code ScopedVal}.
     */
    public static <T> ScopedVal<T> newInstance() {
        return new ScopedVal<>();
    }

    /**
     * Creates a new {@link Carrier} with a single mapping from {@code key} to {@code value}.
     */
    public static <T> Carrier where(ScopedVal<T> key, T value) {
        Objects.requireNonNull(key, "key");
        return new Carrier(key, value, null);
    }

    /**
     * Returns {@code true} if this {@code ScopedVal} is bound in the current dynamic scope.
     */
    public boolean isBound() {
        return storage.get() != null;
    }

    /**
     * Returns the value of this {@code ScopedVal} if bound in the current thread.
     *
     * @throws NoSuchElementException if not bound
     */
    @SuppressWarnings("unchecked")
    public T get() {
        Object raw = storage.get();
        if (raw == null) {
            throw new NoSuchElementException("ScopedVal is not bound");
        }
        return raw == NULL_SENTINEL ? null : (T) raw;
    }

    /**
     * Returns the bound value if bound, otherwise returns {@code other}.
     */
    @SuppressWarnings("unchecked")
    public T orElse(T other) {
        Object raw = storage.get();
        if (raw == null) {
            return other;
        }
        return raw == NULL_SENTINEL ? null : (T) raw;
    }

    /**
     * Returns the bound value if bound, otherwise throws the exception produced by
     * {@code exceptionSupplier}.
     */
    @SuppressWarnings("unchecked")
    public <X extends Throwable> T orElseThrow(Supplier<? extends X> exceptionSupplier) throws X {
        Objects.requireNonNull(exceptionSupplier, "exceptionSupplier");
        Object raw = storage.get();
        if (raw == null) {
            throw exceptionSupplier.get();
        }
        return raw == NULL_SENTINEL ? null : (T) raw;
    }

    private <R, X extends Throwable> R bindAndCall(Object newValue, CallableOp<? extends R, X> op) throws X {
        Object previous = storage.get();
        storage.set(newValue == null ? NULL_SENTINEL : newValue);
        try {
            return op.call();
        } finally {
            if (previous == null) {
                storage.remove();
            } else {
                storage.set(previous);
            }
        }
    }

    /**
     * Functional interface mirroring {@code java.lang.ScopedValue.CallableOp}.
     */
    @FunctionalInterface
    public interface CallableOp<T, X extends Throwable> {
        T call() throws X;
    }

    /**
     * Immutable chain of {@code ScopedVal} bindings mirroring {@code java.lang.ScopedValue.Carrier}.
     */
    public static final class Carrier {

        private final ScopedVal<?> key;
        private final Object value;
        private final Carrier prev;

        private Carrier(ScopedVal<?> key, Object value, Carrier prev) {
            this.key = key;
            this.value = value;
            this.prev = prev;
        }

        /**
         * Returns a new {@code Carrier} with the mappings from this carrier plus the new mapping.
         */
        public <T> Carrier where(ScopedVal<T> key, T value) {
            Objects.requireNonNull(key, "key");
            return new Carrier(key, value, this);
        }

        /**
         * Returns the value mapped to {@code key} in this carrier.
         *
         * @throws NoSuchElementException if {@code key} is not mapped in this carrier
         */
        @SuppressWarnings("unchecked")
        public <T> T get(ScopedVal<T> key) {
            Objects.requireNonNull(key, "key");
            for (Carrier c = this; c != null; c = c.prev) {
                if (c.key == key) {
                    return (T) c.value;
                }
            }
            throw new NoSuchElementException("Key not found in Carrier");
        }

        /**
         * Invokes {@code op} with all mappings in this carrier bound for the duration of the call.
         */
        public <R, X extends Throwable> R call(CallableOp<? extends R, X> op) throws X {
            Objects.requireNonNull(op, "op");
            if (prev == null) {
                return key.bindAndCall(value, op);
            }
            return bindChainAndCall(this, op);
        }

        /**
         * Runs {@code op} with all mappings in this carrier bound for the duration of the execution.
         */
        public void run(Runnable op) {
            Objects.requireNonNull(op, "op");
            call(() -> {
                op.run();
                return null;
            });
        }

        private static <R, X extends Throwable> R bindChainAndCall(Carrier carrier,
                                                                   CallableOp<? extends R, X> op) throws X {
            if (carrier == null) {
                return op.call();
            }
            return bindChainAndCall(carrier.prev, () -> carrier.key.bindAndCall(carrier.value, op));
        }
    }
}
