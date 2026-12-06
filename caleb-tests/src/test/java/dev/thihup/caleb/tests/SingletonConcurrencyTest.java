package dev.thihup.caleb.tests;

import dev.thihup.caleb.core.cdi.EjbLiteExtension;
import dev.thihup.caleb.core.interceptor.EjbConcurrencyInterceptor;
import jakarta.ejb.AccessTimeout;
import jakarta.ejb.ConcurrentAccessException;
import jakarta.ejb.ConcurrentAccessTimeoutException;
import jakarta.ejb.Lock;
import jakarta.ejb.LockType;
import jakarta.ejb.Singleton;
import jakarta.enterprise.inject.se.SeContainer;
import jakarta.enterprise.inject.se.SeContainerInitializer;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SingletonConcurrencyTest {

    @Singleton
    public static class ConcurrentCounterBean {

        private final CountDownLatch readEntered = new CountDownLatch(2);

        public void holdWriteLock(CountDownLatch entered, CountDownLatch release) throws InterruptedException {
            entered.countDown();
            release.await(5, TimeUnit.SECONDS);
        }

        @AccessTimeout(0)
        public void zeroTimeoutWrite() {
            // requires write lock
        }

        @AccessTimeout(value = 50, unit = TimeUnit.MILLISECONDS)
        public void shortTimeoutWrite() {
            // requires write lock
        }

        @Lock(LockType.READ)
        public boolean concurrentRead() throws InterruptedException {
            readEntered.countDown();
            return readEntered.await(2, TimeUnit.SECONDS);
        }
    }

    @Test
    void readLocksRunConcurrentlyWhileWriteLocksEnforceAccessTimeout() throws Exception {
        try (SeContainer container = SeContainerInitializer.newInstance()
                .disableDiscovery()
                .addExtensions(new EjbLiteExtension())
                .addBeanClasses(EjbConcurrencyInterceptor.class, ConcurrentCounterBean.class)
                .initialize()) {

            ConcurrentCounterBean bean = container.select(ConcurrentCounterBean.class).get();
            ExecutorService executor = Executors.newFixedThreadPool(3);
            try {
                // 1. Multiple READ calls proceed simultaneously without blocking each other
                Future<Boolean> r1 = executor.submit(bean::concurrentRead);
                Future<Boolean> r2 = executor.submit(bean::concurrentRead);
                assertTrue(r1.get(3, TimeUnit.SECONDS));
                assertTrue(r2.get(3, TimeUnit.SECONDS));

                // 2. While WRITE lock is held, @AccessTimeout(0) throws ConcurrentAccessException
                //    and @AccessTimeout(50ms) throws ConcurrentAccessTimeoutException
                CountDownLatch writeEntered = new CountDownLatch(1);
                CountDownLatch writeRelease = new CountDownLatch(1);
                Future<?> writer = executor.submit(() -> {
                    bean.holdWriteLock(writeEntered, writeRelease);
                    return null;
                });

                assertTrue(writeEntered.await(2, TimeUnit.SECONDS));
                try {
                    assertThrows(ConcurrentAccessException.class, bean::zeroTimeoutWrite);
                    assertThrows(ConcurrentAccessTimeoutException.class, bean::shortTimeoutWrite);
                } finally {
                    writeRelease.countDown();
                }
                assertEquals(null, writer.get(3, TimeUnit.SECONDS));
            } finally {
                executor.shutdownNow();
            }
        }
    }
}
