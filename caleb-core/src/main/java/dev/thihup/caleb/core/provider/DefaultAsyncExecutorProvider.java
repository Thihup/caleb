package dev.thihup.caleb.core.provider;

import dev.thihup.caleb.spi.AsyncExecutorProvider;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Default daemon thread-pool {@link AsyncExecutorProvider} for {@code @Asynchronous} EJB methods.
 */
public class DefaultAsyncExecutorProvider implements AsyncExecutorProvider {

    private static final AtomicInteger THREAD_SEQ = new AtomicInteger();

    private final ExecutorService executorService = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "ejb-lite-async-" + THREAD_SEQ.incrementAndGet());
        thread.setDaemon(true);
        return thread;
    });

    public DefaultAsyncExecutorProvider() {
    }

    @Override
    public int priority() {
        return 0;
    }

    @Override
    public ExecutorService getExecutorService() {
        return executorService;
    }

    @Override
    public void shutdown() {
        executorService.shutdown();
    }
}
