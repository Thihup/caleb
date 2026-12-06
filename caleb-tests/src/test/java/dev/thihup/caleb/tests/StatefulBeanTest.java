package dev.thihup.caleb.tests;

import dev.thihup.caleb.core.cdi.EjbLiteExtension;
import dev.thihup.caleb.core.cdi.EjbRegistry;
import dev.thihup.caleb.core.interceptor.EjbConcurrencyInterceptor;
import dev.thihup.caleb.core.interceptor.EjbStatefulInterceptor;
import dev.thihup.caleb.core.metadata.EjbBeanDescriptor;
import dev.thihup.caleb.core.stateful.StatefulInstanceManager;
import dev.thihup.caleb.spi.TransactionProvider;
import jakarta.annotation.PreDestroy;
import jakarta.ejb.AccessTimeout;
import jakarta.ejb.AfterBegin;
import jakarta.ejb.AfterCompletion;
import jakarta.ejb.ApplicationException;
import jakarta.ejb.BeforeCompletion;
import jakarta.ejb.ConcurrentAccessException;
import jakarta.ejb.ConcurrentAccessTimeoutException;
import jakarta.ejb.NoSuchEJBException;
import jakarta.ejb.PostActivate;
import jakarta.ejb.PrePassivate;
import jakarta.ejb.Remove;
import jakarta.ejb.SessionSynchronization;
import jakarta.ejb.Stateful;
import jakarta.ejb.StatefulTimeout;
import jakarta.ejb.TransactionManagement;
import jakarta.ejb.TransactionManagementType;
import jakarta.enterprise.inject.se.SeContainer;
import jakarta.enterprise.inject.se.SeContainerInitializer;
import jakarta.enterprise.inject.spi.DefinitionException;
import jakarta.transaction.TransactionManager;
import org.junit.jupiter.api.Test;

import java.io.Serial;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StatefulBeanTest {

    @ApplicationException(rollback = true)
    public static class BusinessCheckedException extends Exception {
        @Serial
        private static final long serialVersionUID = 1L;

        public BusinessCheckedException(String message) {
            super(message);
        }
    }

    @Stateful
    public static class ShoppingCartBean implements Serializable {
        @Serial
        private static final long serialVersionUID = 1L;
        static final AtomicInteger PRE_DESTROY_COUNT = new AtomicInteger();

        private final ArrayList<String> items = new ArrayList<>();

        public void addItem(String item) {
            items.add(item);
        }

        public List<String> getItems() {
            return List.copyOf(items);
        }

        @Remove
        public int checkout() {
            return items.size();
        }

        @Remove(retainIfException = true)
        public void removeRetainOnAppException(boolean throwAppException) throws BusinessCheckedException {
            if (throwAppException) {
                throw new BusinessCheckedException("retained");
            }
            throw new IllegalStateException("system failure");
        }

        @Remove(retainIfException = false)
        public void removeDropOnAppException() throws BusinessCheckedException {
            throw new BusinessCheckedException("dropped");
        }

        @PreDestroy
        void onDestroy() {
            PRE_DESTROY_COUNT.incrementAndGet();
        }
    }

    @Stateful
    @StatefulTimeout(value = 40, unit = TimeUnit.MILLISECONDS)
    public static class ExpiringBean {
        private static final AtomicInteger DESTROY_COUNT = new AtomicInteger();

        public String ping() {
            return "pong";
        }

        @PreDestroy
        void destroy() {
            DESTROY_COUNT.incrementAndGet();
        }
    }

    @Stateful
    public static class SerializedStatefulBean {
        public void holdLock(CountDownLatch entered, CountDownLatch release) throws InterruptedException {
            entered.countDown();
            release.await(5, TimeUnit.SECONDS);
        }

        @AccessTimeout(0)
        public void failFast() {
            // requires instance lock
        }

        @AccessTimeout(value = 50, unit = TimeUnit.MILLISECONDS)
        public void failAfterTimeout() {
            // requires instance lock
        }
    }

    @Stateful(passivationCapable = true)
    public static class PassivatableBean implements Serializable {
        @Serial
        private static final long serialVersionUID = 1L;

        private final ArrayList<String> events = new ArrayList<>();

        @PrePassivate
        void passivate() {
            events.add("prePassivate");
        }

        @PostActivate
        void activate() {
            events.add("postActivate");
        }

        public List<String> touch() {
            events.add("touch");
            return List.copyOf(events);
        }
    }

    @Stateful(passivationCapable = false)
    public static class NonPassivatableBean {
        private boolean passivated;

        @PrePassivate
        void passivate() {
            passivated = true;
        }

        public boolean wasPassivated() {
            return passivated;
        }
    }

    @Stateful
    public static class SyncInterfaceBean implements SessionSynchronization {
        private final List<String> callbacks = new CopyOnWriteArrayList<>();

        @Override
        public void afterBegin() {
            callbacks.add("afterBegin");
        }

        @Override
        public void beforeCompletion() {
            callbacks.add("beforeCompletion");
        }

        @Override
        public void afterCompletion(boolean committed) {
            callbacks.add("afterCompletion:" + committed);
        }

        public void doWork() {
            callbacks.add("doWork");
        }

        public List<String> callbacks() {
            return List.copyOf(callbacks);
        }
    }

    @Stateful
    public static class AnnotatedSyncBean {
        private final List<String> callbacks = new CopyOnWriteArrayList<>();

        @AfterBegin
        void begin() {
            callbacks.add("afterBegin");
        }

        @BeforeCompletion
        void before() {
            callbacks.add("beforeCompletion");
        }

        @AfterCompletion
        void after(boolean committed) {
            callbacks.add("afterCompletion:" + committed);
        }

        public void doWork() {
            callbacks.add("doWork");
        }

        public List<String> callbacks() {
            return List.copyOf(callbacks);
        }
    }

    @Stateful
    @TransactionManagement(TransactionManagementType.BEAN)
    public static class InvalidBmtSyncBean implements SessionSynchronization {
        @Override
        public void afterBegin() {
        }

        @Override
        public void beforeCompletion() {
        }

        @Override
        public void afterCompletion(boolean committed) {
        }
    }

    private static SeContainer newContainer(Class<?>... beanClasses) {
        Class<?>[] all = new Class<?>[beanClasses.length + 2];
        all[0] = EjbConcurrencyInterceptor.class;
        all[1] = EjbStatefulInterceptor.class;
        System.arraycopy(beanClasses, 0, all, 2, beanClasses.length);
        return SeContainerInitializer.newInstance()
                .disableDiscovery()
                .addExtensions(new EjbLiteExtension())
                .addBeanClasses(all)
                .initialize();
    }

    @Test
    void conversationalStateAndRemoveLifecycleWork() {
        ShoppingCartBean.PRE_DESTROY_COUNT.set(0);
        try (SeContainer container = newContainer(ShoppingCartBean.class)) {
            ShoppingCartBean cart1 = container.select(ShoppingCartBean.class).get();
            ShoppingCartBean cart2 = container.select(ShoppingCartBean.class).get();

            cart1.addItem("book");
            cart1.addItem("pen");
            cart2.addItem("laptop");

            assertEquals(List.of("book", "pen"), cart1.getItems());
            assertEquals(List.of("laptop"), cart2.getItems());
            assertNotEquals(cart1, cart2);

            assertEquals(2, cart1.checkout());
            assertEquals(1, ShoppingCartBean.PRE_DESTROY_COUNT.get());
            assertThrows(NoSuchEJBException.class, cart1::getItems);

            // cart2 remains active independently
            assertEquals(List.of("laptop"), cart2.getItems());

            // retainIfException = true retains on application exception
            ShoppingCartBean cart3 = container.select(ShoppingCartBean.class).get();
            cart3.addItem("keep");
            assertThrows(BusinessCheckedException.class, () -> cart3.removeRetainOnAppException(true));
            assertEquals(1, ShoppingCartBean.PRE_DESTROY_COUNT.get());
            assertEquals(List.of("keep"), cart3.getItems());

            // system exception discards without @PreDestroy even when retainIfException = true
            assertThrows(IllegalStateException.class, () -> cart3.removeRetainOnAppException(false));
            assertEquals(1, ShoppingCartBean.PRE_DESTROY_COUNT.get());
            assertThrows(NoSuchEJBException.class, cart3::getItems);

            // retainIfException = false removes on application exception with @PreDestroy
            ShoppingCartBean cart4 = container.select(ShoppingCartBean.class).get();
            assertThrows(BusinessCheckedException.class, cart4::removeDropOnAppException);
            assertEquals(2, ShoppingCartBean.PRE_DESTROY_COUNT.get());
            assertThrows(NoSuchEJBException.class, cart4::getItems);
        }
    }

    @Test
    void statefulTimeoutExpiresIdleBean() throws Exception {
        ExpiringBean.DESTROY_COUNT.set(0);
        try (SeContainer container = newContainer(ExpiringBean.class)) {
            ExpiringBean bean = container.select(ExpiringBean.class).get();
            assertEquals("pong", bean.ping());

            Thread.sleep(70);

            assertThrows(NoSuchEJBException.class, bean::ping);
            assertEquals(1, ExpiringBean.DESTROY_COUNT.get());
        }
    }

    @Test
    void serializedAccessEnforcesAccessTimeout() throws Exception {
        try (SeContainer container = newContainer(SerializedStatefulBean.class)) {
            SerializedStatefulBean bean = container.select(SerializedStatefulBean.class).get();
            ExecutorService executor = Executors.newSingleThreadExecutor();
            try {
                CountDownLatch entered = new CountDownLatch(1);
                CountDownLatch release = new CountDownLatch(1);
                Future<?> holder = executor.submit(() -> {
                    bean.holdLock(entered, release);
                    return null;
                });

                assertTrue(entered.await(2, TimeUnit.SECONDS));
                try {
                    assertThrows(ConcurrentAccessException.class, bean::failFast);
                    assertThrows(ConcurrentAccessTimeoutException.class, bean::failAfterTimeout);
                } finally {
                    release.countDown();
                }
                holder.get(3, TimeUnit.SECONDS);
            } finally {
                executor.shutdownNow();
            }
        }
    }

    @Test
    void passivationAndActivationCallbacksRespectPassivationCapableFlag() {
        try (SeContainer container = newContainer(PassivatableBean.class, NonPassivatableBean.class)) {
            EjbRegistry registry = container.select(EjbRegistry.class).get();
            StatefulInstanceManager manager = container.select(StatefulInstanceManager.class).get();

            PassivatableBean passivatable = container.select(PassivatableBean.class).get();
            passivatable.touch();

            EjbBeanDescriptor passDesc = registry.findByClass(PassivatableBean.class).orElseThrow();
            assertTrue(manager.passivate(passivatable, passDesc));

            assertEquals(List.of("touch", "prePassivate", "postActivate", "touch"), passivatable.touch());

            NonPassivatableBean nonPass = container.select(NonPassivatableBean.class).get();
            EjbBeanDescriptor nonPassDesc = registry.findByClass(NonPassivatableBean.class).orElseThrow();
            assertFalse(manager.passivate(nonPass, nonPassDesc));
            assertFalse(nonPass.wasPassivated());
        }
    }

    @Test
    void sessionSynchronizationWorksForCommitAndRollback() throws Exception {
        try (SeContainer container = newContainer(SyncInterfaceBean.class, AnnotatedSyncBean.class)) {
            TransactionManager tm = container.select(TransactionProvider.class).get().getTransactionManager();
            SyncInterfaceBean ifaceBean = container.select(SyncInterfaceBean.class).get();
            AnnotatedSyncBean annotatedBean = container.select(AnnotatedSyncBean.class).get();

            tm.begin();
            ifaceBean.doWork();
            ifaceBean.doWork();
            annotatedBean.doWork();
            tm.commit();

            assertEquals(List.of("afterBegin", "doWork", "doWork", "beforeCompletion", "afterCompletion:true"),
                    ifaceBean.callbacks());
            assertEquals(List.of("afterBegin", "doWork", "beforeCompletion", "afterCompletion:true"),
                    annotatedBean.callbacks());

            tm.begin();
            annotatedBean.doWork();
            tm.rollback();

            assertEquals(List.of(
                    "afterBegin", "doWork", "beforeCompletion", "afterCompletion:true",
                    "afterBegin", "doWork", "afterCompletion:false"),
                    annotatedBean.callbacks());
        }
    }

    @Test
    void bmtBeanDeclaringSessionSynchronizationFailsDeployment() {
        assertThrows(DefinitionException.class, () -> {
            try (SeContainer container = newContainer(InvalidBmtSyncBean.class)) {
                assertTrue(container.isRunning());
            }
        });
    }
}
