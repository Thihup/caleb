package dev.thihup.caleb.spi;

import java.util.concurrent.ScheduledExecutorService;

/**
 * Service Provider Interface managing timer scheduling and optional persistence.
 * In EJB Lite, only non-persistent timers are required ({@link #supportsPersistentTimers()} returns {@code false}).
 */
public interface TimerStoreProvider {

    int priority();

    boolean supportsPersistentTimers();

    ScheduledExecutorService getScheduler();

    default void shutdown() {
        // Optional cleanup hook on container shutdown
    }
}
