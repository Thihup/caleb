package dev.thihup.caleb.core.provider;

import dev.thihup.caleb.spi.TimerStoreProvider;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Default non-persistent {@link TimerStoreProvider} using a scheduled daemon thread pool.
 */
public class InMemoryTimerStoreProvider implements TimerStoreProvider {

    private static final AtomicInteger THREAD_SEQ = new AtomicInteger();

    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(
            Math.max(2, Runtime.getRuntime().availableProcessors() / 2),
            runnable -> {
                Thread thread = new Thread(runnable, "ejb-lite-timer-" + THREAD_SEQ.incrementAndGet());
                thread.setDaemon(true);
                return thread;
            }
    );

    public InMemoryTimerStoreProvider() {
    }

    @Override
    public int priority() {
        return 0;
    }

    @Override
    public boolean supportsPersistentTimers() {
        return false;
    }

    @Override
    public ScheduledExecutorService getScheduler() {
        return scheduler;
    }

    @Override
    public void shutdown() {
        scheduler.shutdown();
    }
}
