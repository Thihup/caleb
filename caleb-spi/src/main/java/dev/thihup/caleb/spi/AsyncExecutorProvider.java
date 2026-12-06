package dev.thihup.caleb.spi;

import java.util.concurrent.ExecutorService;

/**
 * Service Provider Interface supplying the executor used by local {@code @Asynchronous} EJB methods.
 */
public interface AsyncExecutorProvider {

    int priority();

    ExecutorService getExecutorService();

    default void shutdown() {
        // Optional cleanup hook on container shutdown
    }
}
