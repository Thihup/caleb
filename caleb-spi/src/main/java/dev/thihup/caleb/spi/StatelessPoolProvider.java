package dev.thihup.caleb.spi;

import java.util.function.Supplier;

/**
 * SPI for pooling {@code @Stateless} Session Bean instances (Jakarta Enterprise Beans 4.0 §4.7).
 *
 * <p>Implementations guarantee that a pooled instance is never shared concurrently across threads,
 * return healthy instances to the pool on normal completion or application exceptions, and discard
 * instances without invoking {@code @PreDestroy} on system exceptions (§14.3.1).</p>
 */
public interface StatelessPoolProvider {

    /**
     * Handle representing a borrowed {@code @Stateless} bean instance and its lifecycle callbacks.
     *
     * @param instance                 the CDI-managed bean instance
     * @param destroyWithPreDestroy    destroys the instance normally (invoking {@code @PreDestroy})
     * @param discardWithoutPreDestroy discards the instance after a system exception (skipping {@code @PreDestroy})
     * @param <T>                      bean type
     */
    record PooledInstance<T>(
            T instance,
            Runnable destroyWithPreDestroy,
            Runnable discardWithoutPreDestroy
    ) {
    }

    /**
     * Provider priority; higher values take precedence over lower values.
     */
    default int priority() {
        return 0;
    }

    /**
     * Borrows an idle instance for {@code ejbName}, or creates a new one using {@code factory}.
     *
     * @param ejbName the EJB name
     * @param factory supplier invoked when no idle instance is available and a new instance is permitted
     * @param <T>     bean type
     * @return a borrowed {@link PooledInstance}
     * @throws jakarta.ejb.ConcurrentAccessTimeoutException if strict pooling is enabled and the borrow times out
     */
    <T> PooledInstance<T> borrow(String ejbName, Supplier<PooledInstance<T>> factory);

    /**
     * Returns a healthy instance back to the pool (or destroys it with {@code @PreDestroy} if the pool is full).
     *
     * @param ejbName  the EJB name
     * @param instance the borrowed instance
     */
    void release(String ejbName, PooledInstance<?> instance);

    /**
     * Discards an instance after a system exception without invoking {@code @PreDestroy}.
     *
     * @param ejbName  the EJB name
     * @param instance the borrowed instance
     */
    void discard(String ejbName, PooledInstance<?> instance);

    /**
     * Destroys all idle pooled instances (invoking {@code @PreDestroy}) during container shutdown.
     */
    void shutdown();
}
