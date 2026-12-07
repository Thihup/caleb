package dev.thihup.caleb.core.provider;

import dev.thihup.caleb.spi.StatelessPoolProvider;
import jakarta.ejb.ConcurrentAccessTimeoutException;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Default in-memory {@link StatelessPoolProvider} supporting both elastic pooling
 * (default: {@code maxSize=32, strictPooling=false}) and strict semaphore-bounded pooling
 * ({@code strictPooling=true, borrowTimeoutMs=5000}).
 *
 * <p>Configuration system properties:</p>
 * <ul>
 *   <li>{@code dev.thihup.caleb.stateless.pool.maxSize} — maximum pooled instances per EJB (default {@code 32}; {@code 0} = unbounded)</li>
 *   <li>{@code dev.thihup.caleb.stateless.pool.strictPooling} — block when {@code maxSize} is reached instead of creating temporary instances (default {@code false})</li>
 *   <li>{@code dev.thihup.caleb.stateless.pool.borrowTimeoutMs} — wait timeout in milliseconds when {@code strictPooling=true} (default {@code 5000}; {@code < 0} = wait indefinitely)</li>
 * </ul>
 */
public class DefaultStatelessPoolProvider implements StatelessPoolProvider {

    public static final String PROP_MAX_SIZE = "dev.thihup.caleb.stateless.pool.maxSize";
    public static final String PROP_STRICT_POOLING = "dev.thihup.caleb.stateless.pool.strictPooling";
    public static final String PROP_BORROW_TIMEOUT_MS = "dev.thihup.caleb.stateless.pool.borrowTimeoutMs";

    private static final int DEFAULT_MAX_SIZE = 32;
    private static final long DEFAULT_BORROW_TIMEOUT_MS = 5_000L;

    private final ConcurrentHashMap<String, BeanPool> pools = new ConcurrentHashMap<>();

    public DefaultStatelessPoolProvider() {
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> PooledInstance<T> borrow(String ejbName, Supplier<PooledInstance<T>> factory) {
        BeanPool pool = pools.computeIfAbsent(ejbName, key -> createPool());
        pool.acquirePermitIfStrict(ejbName);
        try {
            PooledInstance<?> idle = pool.idle.pollFirst();
            if (idle != null) {
                return (PooledInstance<T>) idle;
            }
            return factory.get();
        } catch (Throwable t) {
            pool.releasePermitIfStrict();
            throw t;
        }
    }

    @Override
    public void release(String ejbName, PooledInstance<?> instance) {
        if (instance == null) {
            return;
        }
        BeanPool pool = pools.get(ejbName);
        if (pool == null) {
            safeRun(instance.destroyWithPreDestroy());
            return;
        }
        try {
            if (pool.maxSize <= 0 || pool.idle.size() < pool.maxSize) {
                pool.idle.offerFirst(instance);
            } else {
                safeRun(instance.destroyWithPreDestroy());
            }
        } finally {
            pool.releasePermitIfStrict();
        }
    }

    @Override
    public void discard(String ejbName, PooledInstance<?> instance) {
        if (instance == null) {
            return;
        }
        BeanPool pool = pools.get(ejbName);
        try {
            safeRun(instance.discardWithoutPreDestroy());
        } finally {
            if (pool != null) {
                pool.releasePermitIfStrict();
            }
        }
    }

    @Override
    public void shutdown() {
        for (BeanPool pool : pools.values()) {
            PooledInstance<?> idle;
            while ((idle = pool.idle.pollFirst()) != null) {
                safeRun(idle.destroyWithPreDestroy());
            }
        }
        pools.clear();
    }

    private static BeanPool createPool() {
        int maxSize = parseIntProperty(PROP_MAX_SIZE, DEFAULT_MAX_SIZE);
        boolean strict = Boolean.parseBoolean(System.getProperty(PROP_STRICT_POOLING, "false"));
        long borrowTimeoutMs = parseLongProperty(PROP_BORROW_TIMEOUT_MS, DEFAULT_BORROW_TIMEOUT_MS);
        return new BeanPool(maxSize, strict, borrowTimeoutMs);
    }

    private static int parseIntProperty(String name, int defaultValue) {
        String raw = System.getProperty(name);
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }

    private static long parseLongProperty(String name, long defaultValue) {
        String raw = System.getProperty(name);
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }

    private static void safeRun(Runnable action) {
        if (action == null) {
            return;
        }
        try {
            action.run();
        } catch (RuntimeException ignored) {
            // Best-effort pool cleanup
        }
    }

    private static final class BeanPool {
        private final int maxSize;
        private final long borrowTimeoutMs;
        private final Semaphore semaphore;
        private final ConcurrentLinkedDeque<PooledInstance<?>> idle = new ConcurrentLinkedDeque<>();

        private BeanPool(int maxSize, boolean strict, long borrowTimeoutMs) {
            this.maxSize = maxSize;
            this.borrowTimeoutMs = borrowTimeoutMs;
            this.semaphore = (strict && maxSize > 0) ? new Semaphore(maxSize, true) : null;
        }

        private void acquirePermitIfStrict(String ejbName) {
            if (semaphore == null) {
                return;
            }
            try {
                if (borrowTimeoutMs < 0) {
                    semaphore.acquire();
                    return;
                }
                if (!semaphore.tryAcquire(borrowTimeoutMs, TimeUnit.MILLISECONDS)) {
                    throw new ConcurrentAccessTimeoutException(
                            "Timed out waiting for pooled @Stateless instance of " + ejbName
                                    + " (maxSize=" + maxSize + ", timeoutMs=" + borrowTimeoutMs + ")");
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new ConcurrentAccessTimeoutException(
                        "Interrupted while waiting for pooled @Stateless instance of " + ejbName);
            }
        }

        private void releasePermitIfStrict() {
            if (semaphore != null) {
                semaphore.release();
            }
        }
    }
}
