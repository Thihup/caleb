package dev.thihup.caleb.tests;

import dev.thihup.caleb.core.cdi.EjbLiteExtension;
import dev.thihup.caleb.core.interceptor.EjbAsyncInterceptor;
import dev.thihup.caleb.core.interceptor.EjbConcurrencyInterceptor;
import dev.thihup.caleb.core.interceptor.EjbSecurityInterceptor;
import dev.thihup.caleb.core.interceptor.EjbStatefulInterceptor;
import dev.thihup.caleb.core.interceptor.EjbStatelessPoolInterceptor;
import dev.thihup.caleb.core.interceptor.EjbTransactionInterceptor;
import dev.thihup.caleb.core.interceptor.EjbXmlInterceptor;
import dev.thihup.caleb.core.provider.DefaultStatelessPoolProvider;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.annotation.Resource;
import jakarta.ejb.ApplicationException;
import jakarta.ejb.ConcurrentAccessTimeoutException;
import jakarta.ejb.EJBException;
import jakarta.ejb.Stateless;
import jakarta.ejb.Timeout;
import jakarta.ejb.Timer;
import jakarta.ejb.TimerConfig;
import jakarta.ejb.TimerService;
import jakarta.enterprise.inject.se.SeContainer;
import jakarta.enterprise.inject.se.SeContainerInitializer;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies {@code @Stateless} instance pooling, single-threaded-per-instance guarantee,
 * strict pooling timeouts, system exception discard without {@code @PreDestroy}, and
 * timer isolation (Jakarta Enterprise Beans 4.0 §4.7, §14.3.1, §18.2.5).
 */
class StatelessPoolingTest {

    @ApplicationException(rollback = false)
    public static class RecoverableAppException extends Exception {
        private static final long serialVersionUID = 1L;

        public RecoverableAppException(String msg) {
            super(msg);
        }
    }

    @Stateless
    public static class ConcurrentWorkerBean {

        static final AtomicInteger POST_CONSTRUCT_COUNT = new AtomicInteger();
        static final AtomicInteger PRE_DESTROY_COUNT = new AtomicInteger();
        static final Set<Integer> DESTROYED_IDS = ConcurrentHashMap.newKeySet();
        static volatile CountDownLatch enteredLatch;
        static volatile CountDownLatch releaseLatch;

        private final AtomicInteger activeOnThisInstance = new AtomicInteger();

        @PostConstruct
        void init() {
            POST_CONSTRUCT_COUNT.incrementAndGet();
        }

        @PreDestroy
        void destroy() {
            PRE_DESTROY_COUNT.incrementAndGet();
            DESTROYED_IDS.add(System.identityHashCode(this));
        }

        public int instanceId() {
            return System.identityHashCode(this);
        }

        public int holdUntilReleased() throws InterruptedException {
            int concurrent = activeOnThisInstance.incrementAndGet();
            try {
                if (concurrent > 1) {
                    throw new IllegalStateException("Concurrent execution detected on same @Stateless instance!");
                }
                CountDownLatch entered = enteredLatch;
                if (entered != null) {
                    entered.countDown();
                }
                CountDownLatch release = releaseLatch;
                if (release != null) {
                    assertTrue(release.await(5, TimeUnit.SECONDS), "Timed out waiting for release latch");
                }
                return System.identityHashCode(this);
            } finally {
                activeOnThisInstance.decrementAndGet();
            }
        }

        public int failWithSystemException() {
            throw new IllegalStateException("Simulated system failure on " + System.identityHashCode(this));
        }

        public int failWithApplicationException() throws RecoverableAppException {
            throw new RecoverableAppException("Recoverable failure on " + System.identityHashCode(this));
        }
    }

    @Stateless
    public static class TimerPooledBean {

        static volatile CountDownLatch businessEntered;
        static volatile CountDownLatch businessRelease;
        static volatile CountDownLatch timeoutDone;
        static final AtomicReference<Integer> TIMEOUT_INSTANCE_ID = new AtomicReference<>();

        @Resource
        TimerService timerService;

        public void scheduleQuickTimer() {
            timerService.createSingleActionTimer(30L, new TimerConfig("pool-check", false));
        }

        public int holdBusinessCall() throws InterruptedException {
            CountDownLatch entered = businessEntered;
            if (entered != null) {
                entered.countDown();
            }
            CountDownLatch release = businessRelease;
            if (release != null) {
                assertTrue(release.await(5, TimeUnit.SECONDS));
            }
            return System.identityHashCode(this);
        }

        @Timeout
        void onTimeout(Timer timer) {
            TIMEOUT_INSTANCE_ID.set(System.identityHashCode(this));
            CountDownLatch done = timeoutDone;
            if (done != null) {
                done.countDown();
            }
        }
    }

    private static SeContainer startContainer(Class<?>... beans) {
        Class<?>[] all = new Class<?>[beans.length + 7];
        all[0] = EjbAsyncInterceptor.class;
        all[1] = EjbStatelessPoolInterceptor.class;
        all[2] = EjbSecurityInterceptor.class;
        all[3] = EjbConcurrencyInterceptor.class;
        all[4] = EjbTransactionInterceptor.class;
        all[5] = EjbStatefulInterceptor.class;
        all[6] = EjbXmlInterceptor.class;
        System.arraycopy(beans, 0, all, 7, beans.length);
        return SeContainerInitializer.newInstance()
                .disableDiscovery()
                .addExtensions(new EjbLiteExtension())
                .addBeanClasses(all)
                .initialize();
    }

    @Test
    void concurrentInvocationsUseDistinctInstancesAndSequentialCallsReuse() throws Exception {
        ConcurrentWorkerBean.POST_CONSTRUCT_COUNT.set(0);
        ConcurrentWorkerBean.PRE_DESTROY_COUNT.set(0);
        ConcurrentWorkerBean.DESTROYED_IDS.clear();
        ConcurrentWorkerBean.enteredLatch = new CountDownLatch(2);
        ConcurrentWorkerBean.releaseLatch = new CountDownLatch(1);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try (SeContainer container = startContainer(ConcurrentWorkerBean.class)) {
            ConcurrentWorkerBean bean = container.select(ConcurrentWorkerBean.class).get();

            // Single-threaded sequential calls reuse the primary instance (1 @PostConstruct)
            int firstId = bean.instanceId();
            int secondId = bean.instanceId();
            assertEquals(firstId, secondId);
            assertEquals(1, ConcurrentWorkerBean.POST_CONSTRUCT_COUNT.get());

            // Two simultaneous calls must receive two distinct instances
            Future<Integer> f1 = pool.submit(bean::holdUntilReleased);
            Future<Integer> f2 = pool.submit(bean::holdUntilReleased);

            assertTrue(ConcurrentWorkerBean.enteredLatch.await(5, TimeUnit.SECONDS),
                    "Both threads should enter @Stateless concurrently on separate instances");
            ConcurrentWorkerBean.releaseLatch.countDown();

            int id1 = f1.get(5, TimeUnit.SECONDS);
            int id2 = f2.get(5, TimeUnit.SECONDS);
            assertNotEquals(id1, id2, "Concurrent calls must never share the same @Stateless instance");
            assertEquals(2, ConcurrentWorkerBean.POST_CONSTRUCT_COUNT.get());
        } finally {
            pool.shutdownNow();
            ConcurrentWorkerBean.enteredLatch = null;
            ConcurrentWorkerBean.releaseLatch = null;
        }

        // Shutdown invokes @PreDestroy on both healthy instances
        assertEquals(2, ConcurrentWorkerBean.PRE_DESTROY_COUNT.get());
    }

    @Test
    void strictPoolingBlocksAndThrowsConcurrentAccessTimeoutException() throws Exception {
        String prevMax = System.getProperty(DefaultStatelessPoolProvider.PROP_MAX_SIZE);
        String prevStrict = System.getProperty(DefaultStatelessPoolProvider.PROP_STRICT_POOLING);
        String prevTimeout = System.getProperty(DefaultStatelessPoolProvider.PROP_BORROW_TIMEOUT_MS);

        System.setProperty(DefaultStatelessPoolProvider.PROP_MAX_SIZE, "1");
        System.setProperty(DefaultStatelessPoolProvider.PROP_STRICT_POOLING, "true");
        System.setProperty(DefaultStatelessPoolProvider.PROP_BORROW_TIMEOUT_MS, "150");

        ConcurrentWorkerBean.POST_CONSTRUCT_COUNT.set(0);
        ConcurrentWorkerBean.enteredLatch = new CountDownLatch(1);
        ConcurrentWorkerBean.releaseLatch = new CountDownLatch(1);

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try (SeContainer container = startContainer(ConcurrentWorkerBean.class)) {
            ConcurrentWorkerBean bean = container.select(ConcurrentWorkerBean.class).get();

            Future<Integer> holder = pool.submit(bean::holdUntilReleased);
            assertTrue(ConcurrentWorkerBean.enteredLatch.await(5, TimeUnit.SECONDS));

            assertThrows(ConcurrentAccessTimeoutException.class, bean::instanceId);

            ConcurrentWorkerBean.releaseLatch.countDown();
            holder.get(5, TimeUnit.SECONDS);
            assertEquals(1, ConcurrentWorkerBean.POST_CONSTRUCT_COUNT.get());
        } finally {
            pool.shutdownNow();
            ConcurrentWorkerBean.enteredLatch = null;
            ConcurrentWorkerBean.releaseLatch = null;
            restoreProperty(DefaultStatelessPoolProvider.PROP_MAX_SIZE, prevMax);
            restoreProperty(DefaultStatelessPoolProvider.PROP_STRICT_POOLING, prevStrict);
            restoreProperty(DefaultStatelessPoolProvider.PROP_BORROW_TIMEOUT_MS, prevTimeout);
        }
    }

    @Test
    void systemExceptionDiscardsOnlyFailedInstanceWithoutPreDestroyWhileAppExceptionRetains() throws Exception {
        ConcurrentWorkerBean.POST_CONSTRUCT_COUNT.set(0);
        ConcurrentWorkerBean.PRE_DESTROY_COUNT.set(0);
        ConcurrentWorkerBean.DESTROYED_IDS.clear();
        ConcurrentWorkerBean.enteredLatch = null;
        ConcurrentWorkerBean.releaseLatch = null;

        int discardedId;
        int replacementId;
        try (SeContainer container = startContainer(ConcurrentWorkerBean.class)) {
            ConcurrentWorkerBean bean = container.select(ConcurrentWorkerBean.class).get();

            int initialId = bean.instanceId();

            // Application exception retains the same instance in the pool
            assertThrows(RecoverableAppException.class, bean::failWithApplicationException);
            assertEquals(initialId, bean.instanceId());

            // System exception discards the instance WITHOUT calling @PreDestroy
            discardedId = initialId;
            assertThrows(EJBException.class, bean::failWithSystemException);
            assertFalse(ConcurrentWorkerBean.DESTROYED_IDS.contains(discardedId),
                    "@PreDestroy must not be called on instance discarded due to system exception");

            // Next call gets a fresh instance
            replacementId = bean.instanceId();
            assertNotEquals(discardedId, replacementId);
        }

        // Even after container shutdown, the discarded primary instance must NOT have had @PreDestroy called
        assertFalse(ConcurrentWorkerBean.DESTROYED_IDS.contains(discardedId),
                "@PreDestroy must remain skipped for discarded instance at shutdown");
        assertTrue(ConcurrentWorkerBean.DESTROYED_IDS.contains(replacementId),
                "@PreDestroy must be invoked on healthy pooled instance at shutdown");
    }

    @Test
    void statelessTimeoutUsesSeparatePooledInstanceDuringConcurrentBusinessCall() throws Exception {
        TimerPooledBean.businessEntered = new CountDownLatch(1);
        TimerPooledBean.businessRelease = new CountDownLatch(1);
        TimerPooledBean.timeoutDone = new CountDownLatch(1);
        TimerPooledBean.TIMEOUT_INSTANCE_ID.set(null);

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try (SeContainer container = startContainer(TimerPooledBean.class)) {
            TimerPooledBean bean = container.select(TimerPooledBean.class).get();
            Future<Integer> businessFuture = pool.submit(bean::holdBusinessCall);
            assertTrue(TimerPooledBean.businessEntered.await(5, TimeUnit.SECONDS));

            // Schedule timer while business call holds the first instance
            // (borrow creates a second instance for scheduleQuickTimer, then releases it for timeout)
            bean.scheduleQuickTimer();
            assertTrue(TimerPooledBean.timeoutDone.await(5, TimeUnit.SECONDS), "Timer should fire");

            TimerPooledBean.businessRelease.countDown();
            int businessId = businessFuture.get(5, TimeUnit.SECONDS);
            int timeoutId = TimerPooledBean.TIMEOUT_INSTANCE_ID.get();
            assertNotEquals(businessId, timeoutId,
                    "@Timeout on @Stateless must not run on an instance currently executing a business method");
        } finally {
            pool.shutdownNow();
            TimerPooledBean.businessEntered = null;
            TimerPooledBean.businessRelease = null;
            TimerPooledBean.timeoutDone = null;
        }
    }

    private static void restoreProperty(String key, String previous) {
        if (previous == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, previous);
        }
    }
}
