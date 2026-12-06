package dev.thihup.caleb.tests;

import dev.thihup.caleb.core.cdi.EjbLiteExtension;
import dev.thihup.caleb.core.interceptor.EjbAsyncInterceptor;
import dev.thihup.caleb.core.interceptor.EjbConcurrencyInterceptor;
import dev.thihup.caleb.core.interceptor.EjbStatefulInterceptor;
import dev.thihup.caleb.core.interceptor.EjbTransactionInterceptor;
import dev.thihup.caleb.core.provider.ThreadLocalSecurityContextProvider;
import dev.thihup.caleb.spi.TransactionProvider;
import jakarta.annotation.Resource;
import jakarta.ejb.AsyncResult;
import jakarta.ejb.Asynchronous;
import jakarta.ejb.EJB;
import jakarta.ejb.EJBException;
import jakarta.ejb.EJBTransactionRequiredException;
import jakarta.ejb.SessionContext;
import jakarta.ejb.Stateless;
import jakarta.ejb.TransactionAttribute;
import jakarta.ejb.TransactionAttributeType;
import jakarta.enterprise.context.RequestScoped;
import jakarta.enterprise.inject.se.SeContainer;
import jakarta.enterprise.inject.se.SeContainerInitializer;
import jakarta.enterprise.inject.spi.DefinitionException;
import jakarta.inject.Inject;
import jakarta.transaction.Transaction;
import jakarta.transaction.TransactionManager;
import org.junit.jupiter.api.Test;

import java.io.Serial;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AsyncBeanTest {

    public static class AsyncAppException extends Exception {
        @Serial
        private static final long serialVersionUID = 1L;

        public AsyncAppException(String message) {
            super(message);
        }
    }

    @RequestScoped
    public static class RequestCorrelation {
        private final String correlationId = UUID.randomUUID().toString();

        public String correlationId() {
            return correlationId;
        }
    }

    @Stateless
    public static class AsyncWorkerBean {

        @Resource
        SessionContext sessionContext;

        @Inject
        TransactionProvider txProvider;

        @Inject
        RequestCorrelation requestCorrelation;

        @Asynchronous
        public Future<String> computeAsync(String input) {
            return new AsyncResult<>(input + ":" + Thread.currentThread().getName());
        }

        @Asynchronous
        public void fireAndForget(CountDownLatch latch, AtomicReference<String> threadName) {
            threadName.set(Thread.currentThread().getName());
            latch.countDown();
        }

        @Asynchronous
        public Future<String> failWithAppException() throws AsyncAppException {
            throw new AsyncAppException("bad-input");
        }

        @Asynchronous
        public Future<String> failWithSystemException() {
            throw new IllegalStateException("async-boom");
        }

        @Asynchronous
        public Future<Transaction> asyncRequiredTx() throws Exception {
            return new AsyncResult<>(txProvider.getTransactionManager().getTransaction());
        }

        @Asynchronous
        @TransactionAttribute(TransactionAttributeType.MANDATORY)
        public Future<String> asyncMandatoryTx() {
            return new AsyncResult<>("should-fail");
        }

        @Asynchronous
        public Future<String> asyncCallerSecurity() {
            return new AsyncResult<>(
                    sessionContext.getCallerPrincipal().getName()
                            + ":" + sessionContext.isCallerInRole("ASYNC_USER")
                            + ":" + sessionContext.isCallerInRole("OTHER")
            );
        }

        @Asynchronous
        public Future<String> asyncRequestScopedId() {
            return new AsyncResult<>(requestCorrelation.correlationId());
        }

        @Asynchronous
        public Future<Boolean> cancellableWork(CountDownLatch started,
                                               CountDownLatch release,
                                               CountDownLatch finished,
                                               AtomicBoolean observedCancel) throws InterruptedException {
            started.countDown();
            release.await(5, TimeUnit.SECONDS);
            boolean cancelled = sessionContext.wasCancelCalled();
            observedCancel.set(cancelled);
            finished.countDown();
            return new AsyncResult<>(cancelled);
        }

        public boolean syncWasCancelCalled() {
            return sessionContext.wasCancelCalled();
        }
    }

    @Stateless
    @Asynchronous
    public static class ClassLevelAsyncBean {
        public Future<String> runOnWorker() {
            return new AsyncResult<>(Thread.currentThread().getName());
        }
    }

    @Stateless
    public static class SyncCallerWithTx {
        @EJB
        AsyncWorkerBean worker;

        @Inject
        TransactionProvider txProvider;

        public boolean callerTxDoesNotPropagateToAsync() throws Exception {
            Transaction callerTx = txProvider.getTransactionManager().getTransaction();
            Transaction asyncTx = worker.asyncRequiredTx().get(5, TimeUnit.SECONDS);
            return callerTx != null && asyncTx != null && !callerTx.equals(asyncTx);
        }

        public Future<String> callMandatoryAsyncInsideCallerTx() {
            return worker.asyncMandatoryTx();
        }
    }

    @Stateless
    public static class InvalidAsyncReturnBean {
        @Asynchronous
        public String invalidReturn() {
            return "not-allowed";
        }
    }

    private static SeContainer newContainer(Class<?>... classes) {
        Class<?>[] all = new Class<?>[classes.length + 4];
        all[0] = EjbAsyncInterceptor.class;
        all[1] = EjbConcurrencyInterceptor.class;
        all[2] = EjbTransactionInterceptor.class;
        all[3] = EjbStatefulInterceptor.class;
        System.arraycopy(classes, 0, all, 4, classes.length);
        return SeContainerInitializer.newInstance()
                .disableDiscovery()
                .addExtensions(new EjbLiteExtension())
                .addBeanClasses(all)
                .initialize();
    }

    @Test
    void asyncFutureVoidAndClassLevelWorkOnWorkerThread() throws Exception {
        try (SeContainer container = newContainer(AsyncWorkerBean.class, ClassLevelAsyncBean.class, RequestCorrelation.class)) {
            AsyncWorkerBean worker = container.select(AsyncWorkerBean.class).get();
            ClassLevelAsyncBean classAsync = container.select(ClassLevelAsyncBean.class).get();
            String callerThread = Thread.currentThread().getName();

            String futureResult = worker.computeAsync("hello").get(5, TimeUnit.SECONDS);
            assertTrue(futureResult.startsWith("hello:"), () -> "Unexpected result: " + futureResult);
            assertNotEquals("hello:" + callerThread, futureResult);

            CountDownLatch latch = new CountDownLatch(1);
            AtomicReference<String> voidThread = new AtomicReference<>();
            worker.fireAndForget(latch, voidThread);
            assertTrue(latch.await(5, TimeUnit.SECONDS));
            assertNotEquals(callerThread, voidThread.get());

            String classAsyncThread = classAsync.runOnWorker().get(5, TimeUnit.SECONDS);
            assertNotEquals(callerThread, classAsyncThread);
        }
    }

    @Test
    void asyncExceptionsPropagateThroughExecutionException() {
        try (SeContainer container = newContainer(AsyncWorkerBean.class, RequestCorrelation.class)) {
            AsyncWorkerBean worker = container.select(AsyncWorkerBean.class).get();

            Future<String> appFuture;
            try {
                appFuture = worker.failWithAppException();
            } catch (AsyncAppException ex) {
                throw new AssertionError("Should not throw synchronously", ex);
            }
            ExecutionException appExecEx = assertThrows(ExecutionException.class,
                    () -> appFuture.get(5, TimeUnit.SECONDS));
            assertTrue(appExecEx.getCause() instanceof AsyncAppException);

            Future<String> sysFuture = worker.failWithSystemException();
            ExecutionException sysExecEx = assertThrows(ExecutionException.class,
                    () -> sysFuture.get(5, TimeUnit.SECONDS));
            assertTrue(sysExecEx.getCause() instanceof EJBException);
        }
    }

    @Test
    void callerTransactionDoesNotPropagateAndSecurityAndRequestContextWork() throws Exception {
        try (SeContainer container = newContainer(AsyncWorkerBean.class, SyncCallerWithTx.class, RequestCorrelation.class)) {
            AsyncWorkerBean worker = container.select(AsyncWorkerBean.class).get();
            SyncCallerWithTx caller = container.select(SyncCallerWithTx.class).get();
            TransactionManager tm = container.select(TransactionProvider.class).get().getTransactionManager();

            assertTrue(caller.callerTxDoesNotPropagateToAsync());

            Future<String> mandatoryFuture = caller.callMandatoryAsyncInsideCallerTx();
            ExecutionException mandatoryEx = assertThrows(ExecutionException.class,
                    () -> mandatoryFuture.get(5, TimeUnit.SECONDS));
            assertTrue(mandatoryEx.getCause() instanceof EJBTransactionRequiredException);

            // Caller security context propagates to worker thread
            ThreadLocalSecurityContextProvider.setIdentity(() -> "async-alice", Set.of("ASYNC_USER"));
            String secResult;
            try {
                secResult = worker.asyncCallerSecurity().get(5, TimeUnit.SECONDS);
            } finally {
                ThreadLocalSecurityContextProvider.clearIdentity();
            }
            assertEquals("async-alice:true:false", secResult);

            // Synthetic @RequestScoped context is distinct per async execution
            String req1 = worker.asyncRequestScopedId().get(5, TimeUnit.SECONDS);
            String req2 = worker.asyncRequestScopedId().get(5, TimeUnit.SECONDS);
            assertNotNull(req1);
            assertNotNull(req2);
            assertNotEquals(req1, req2);

            // Caller thread TX remains clean
            assertEquals(jakarta.transaction.Status.STATUS_NO_TRANSACTION, tm.getStatus());
        }
    }

    @Test
    void cancelPropagatesToWasCancelCalledAndSyncCallRejectsIt() throws Exception {
        try (SeContainer container = newContainer(AsyncWorkerBean.class, RequestCorrelation.class)) {
            AsyncWorkerBean worker = container.select(AsyncWorkerBean.class).get();

            CountDownLatch started = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            CountDownLatch finished = new CountDownLatch(1);
            AtomicBoolean observedCancel = new AtomicBoolean(false);

            Future<Boolean> future = worker.cancellableWork(started, release, finished, observedCancel);
            assertTrue(started.await(5, TimeUnit.SECONDS));
            assertFalse(future.cancel(true));
            release.countDown();
            assertTrue(finished.await(5, TimeUnit.SECONDS));

            assertFalse(future.isCancelled());
            assertTrue(observedCancel.get());
            assertTrue(future.get(5, TimeUnit.SECONDS));

            EJBException syncEx = assertThrows(EJBException.class, worker::syncWasCancelCalled);
            assertTrue(syncEx.getCause() instanceof IllegalStateException);
        }
    }

    @Test
    void invalidAsyncReturnTypeFailsDeployment() {
        assertThrows(DefinitionException.class, () -> {
            try (SeContainer container = newContainer(InvalidAsyncReturnBean.class)) {
                assertTrue(container.isRunning());
            }
        });
    }
}
