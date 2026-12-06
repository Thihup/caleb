package dev.thihup.caleb.tests;

import dev.thihup.caleb.core.cdi.EjbLiteExtension;
import dev.thihup.caleb.core.interceptor.EjbConcurrencyInterceptor;
import dev.thihup.caleb.core.interceptor.EjbStatefulInterceptor;
import dev.thihup.caleb.core.interceptor.EjbTransactionInterceptor;
import dev.thihup.caleb.spi.TransactionProvider;
import jakarta.annotation.Resource;
import jakarta.ejb.ApplicationException;
import jakarta.ejb.EJB;
import jakarta.ejb.EJBException;
import jakarta.ejb.EJBTransactionRequiredException;
import jakarta.ejb.EJBTransactionRolledbackException;
import jakarta.ejb.SessionContext;
import jakarta.ejb.SessionSynchronization;
import jakarta.ejb.Stateful;
import jakarta.ejb.Stateless;
import jakarta.ejb.TransactionAttribute;
import jakarta.ejb.TransactionAttributeType;
import jakarta.ejb.TransactionManagement;
import jakarta.ejb.TransactionManagementType;
import jakarta.enterprise.inject.se.SeContainer;
import jakarta.enterprise.inject.se.SeContainerInitializer;
import jakarta.inject.Inject;
import jakarta.transaction.Status;
import jakarta.transaction.Transaction;
import jakarta.transaction.TransactionManager;
import jakarta.transaction.UserTransaction;
import org.junit.jupiter.api.Test;

import java.io.Serial;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TransactionTest {

    public static class CheckedAppException extends Exception {
        @Serial
        private static final long serialVersionUID = 1L;

        public CheckedAppException(String msg) {
            super(msg);
        }
    }

    @ApplicationException(rollback = true, inherited = true)
    public static class RollbackAppException extends RuntimeException {
        @Serial
        private static final long serialVersionUID = 1L;

        public RollbackAppException(String msg) {
            super(msg);
        }
    }

    public static class InheritedRollbackAppException extends RollbackAppException {
        @Serial
        private static final long serialVersionUID = 1L;

        public InheritedRollbackAppException(String msg) {
            super(msg);
        }
    }

    @Stateless
    public static class InnerTxBean {

        @Inject
        TransactionProvider txProvider;

        @Resource
        SessionContext sessionContext;

        private Transaction currentTx() throws Exception {
            return txProvider.getTransactionManager().getTransaction();
        }

        public Transaction required() throws Exception {
            return currentTx();
        }

        @TransactionAttribute(TransactionAttributeType.REQUIRES_NEW)
        public Transaction requiresNew() throws Exception {
            return currentTx();
        }

        @TransactionAttribute(TransactionAttributeType.MANDATORY)
        public Transaction mandatory() throws Exception {
            return currentTx();
        }

        @TransactionAttribute(TransactionAttributeType.SUPPORTS)
        public Transaction supports() throws Exception {
            return currentTx();
        }

        @TransactionAttribute(TransactionAttributeType.NOT_SUPPORTED)
        public Transaction notSupported() throws Exception {
            return currentTx();
        }

        @TransactionAttribute(TransactionAttributeType.NEVER)
        public String never() {
            return "ok";
        }

        public boolean markRollbackOnlyAndCheck() {
            sessionContext.setRollbackOnly();
            return sessionContext.getRollbackOnly();
        }

        public UserTransaction forbiddenGetUserTxInCmt() {
            return sessionContext.getUserTransaction();
        }

        public void throwCheckedAppException() throws CheckedAppException {
            throw new CheckedAppException("checked");
        }

        public void throwInheritedRollbackAppException() {
            throw new InheritedRollbackAppException("rollback");
        }

        public void throwSystemException() {
            throw new IllegalStateException("boom");
        }
    }

    @Stateless
    public static class OuterCallerBean {

        @EJB
        InnerTxBean inner;

        @Inject
        TransactionProvider txProvider;

        @Resource
        SessionContext sessionContext;

        public Transaction[] callRequiredAndRequiresNew() throws Exception {
            Transaction outerTx = txProvider.getTransactionManager().getTransaction();
            Transaction joinedTx = inner.required();
            Transaction separateTx = inner.requiresNew();
            Transaction afterRequiresNew = txProvider.getTransactionManager().getTransaction();
            Transaction suspendedTx = inner.notSupported();
            Transaction afterNotSupported = txProvider.getTransactionManager().getTransaction();
            return new Transaction[]{outerTx, joinedTx, separateTx, afterRequiresNew, suspendedTx, afterNotSupported};
        }

        public boolean callInnerCheckedException() {
            try {
                inner.throwCheckedAppException();
            } catch (CheckedAppException expected) {
                return sessionContext.getRollbackOnly();
            }
            return true;
        }

        public boolean callInnerRollbackAppException() {
            try {
                inner.throwInheritedRollbackAppException();
            } catch (InheritedRollbackAppException expected) {
                return sessionContext.getRollbackOnly();
            }
            return false;
        }

        public void callInnerSystemException() {
            inner.throwSystemException();
        }
    }

    @Stateless
    @TransactionManagement(TransactionManagementType.BEAN)
    public static class StatelessBmtBean {
        @Resource
        SessionContext sessionContext;

        public int commitWork() throws Exception {
            UserTransaction ut = sessionContext.getUserTransaction();
            ut.begin();
            int during = ut.getStatus();
            ut.commit();
            return during;
        }

        public void leakOpenTransaction() throws Exception {
            sessionContext.getUserTransaction().begin();
        }

        public boolean forbiddenGetRollbackOnly() {
            return sessionContext.getRollbackOnly();
        }
    }

    @Stateful
    @TransactionManagement(TransactionManagementType.BEAN)
    public static class StatefulBmtBean {
        @Resource
        SessionContext sessionContext;

        private int statusDuringSecondCall;

        public void beginWork() throws Exception {
            sessionContext.getUserTransaction().begin();
        }

        public int commitWork() throws Exception {
            UserTransaction ut = sessionContext.getUserTransaction();
            statusDuringSecondCall = ut.getStatus();
            ut.commit();
            return statusDuringSecondCall;
        }
    }

    @Stateful
    public static class CmtSyncStatefulBean implements SessionSynchronization {
        private final List<String> log = new CopyOnWriteArrayList<>();

        @Override
        public void afterBegin() {
            log.add("afterBegin");
        }

        @Override
        public void beforeCompletion() {
            log.add("beforeCompletion");
        }

        @Override
        public void afterCompletion(boolean committed) {
            log.add("afterCompletion:" + committed);
        }

        public void work() {
            log.add("work");
        }

        @TransactionAttribute(TransactionAttributeType.NOT_SUPPORTED)
        public List<String> log() {
            return List.copyOf(log);
        }
    }

    private static SeContainer newContainer(Class<?>... classes) {
        Class<?>[] all = new Class<?>[classes.length + 3];
        all[0] = EjbConcurrencyInterceptor.class;
        all[1] = EjbTransactionInterceptor.class;
        all[2] = EjbStatefulInterceptor.class;
        System.arraycopy(classes, 0, all, 3, classes.length);
        return SeContainerInitializer.newInstance()
                .disableDiscovery()
                .addExtensions(new EjbLiteExtension())
                .addBeanClasses(all)
                .initialize();
    }

    @Test
    void cmtAttributesManageTransactionsCorrectly() throws Exception {
        try (SeContainer container = newContainer(InnerTxBean.class, OuterCallerBean.class)) {
            InnerTxBean inner = container.select(InnerTxBean.class).get();
            OuterCallerBean outer = container.select(OuterCallerBean.class).get();
            TransactionManager tm = container.select(TransactionProvider.class).get().getTransactionManager();

            assertNotNull(inner.required());
            assertNull(inner.supports());
            assertNull(inner.notSupported());
            assertEquals("ok", inner.never());
            assertThrows(EJBTransactionRequiredException.class, inner::mandatory);

            Transaction[] txTrace = outer.callRequiredAndRequiresNew();
            assertNotNull(txTrace[0]); // outerTx
            assertEquals(txTrace[0], txTrace[1]); // REQUIRED joined outerTx
            assertNotNull(txTrace[2]);
            assertNotEquals(txTrace[0], txTrace[2]); // REQUIRES_NEW started distinct TX
            assertEquals(txTrace[0], txTrace[3]); // outerTx resumed after REQUIRES_NEW
            assertNull(txTrace[4]); // NOT_SUPPORTED ran without TX
            assertEquals(txTrace[0], txTrace[5]); // outerTx resumed after NOT_SUPPORTED

            tm.begin();
            try {
                assertThrows(EJBException.class, inner::never);
                assertEquals(tm.getTransaction(), inner.mandatory());
                assertEquals(tm.getTransaction(), inner.supports());
            } finally {
                tm.rollback();
            }

            assertTrue(inner.markRollbackOnlyAndCheck());
            EJBException illegalGetUserTx = assertThrows(EJBException.class, inner::forbiddenGetUserTxInCmt);
            assertTrue(illegalGetUserTx.getCause() instanceof IllegalStateException);
        }
    }

    @Test
    void cmtExceptionClassificationFollowsSpec() {
        try (SeContainer container = newContainer(InnerTxBean.class, OuterCallerBean.class)) {
            InnerTxBean inner = container.select(InnerTxBean.class).get();
            OuterCallerBean outer = container.select(OuterCallerBean.class).get();

            // Direct calls without caller TX
            assertThrows(CheckedAppException.class, inner::throwCheckedAppException);
            assertThrows(InheritedRollbackAppException.class, inner::throwInheritedRollbackAppException);
            assertThrows(EJBException.class, inner::throwSystemException);

            // Calls from outer REQUIRED TX
            assertFalse(outer.callInnerCheckedException());
            assertTrue(outer.callInnerRollbackAppException());
            assertThrows(EJBTransactionRolledbackException.class, outer::callInnerSystemException);
        }
    }

    @Test
    void bmtStatelessAndStatefulTransactionsWork() throws Exception {
        try (SeContainer container = newContainer(StatelessBmtBean.class, StatefulBmtBean.class)) {
            StatelessBmtBean statelessBmt = container.select(StatelessBmtBean.class).get();
            TransactionManager tm = container.select(TransactionProvider.class).get().getTransactionManager();

            assertEquals(Status.STATUS_ACTIVE, statelessBmt.commitWork());
            EJBException bmtEx = assertThrows(EJBException.class, statelessBmt::forbiddenGetRollbackOnly);
            assertTrue(bmtEx.getCause() instanceof IllegalStateException);
            assertThrows(EJBException.class, statelessBmt::leakOpenTransaction);
            assertEquals(Status.STATUS_NO_TRANSACTION, tm.getStatus());

            // Caller TX is suspended during BMT and resumed afterward
            StatefulBmtBean statefulBmt = container.select(StatefulBmtBean.class).get();
            statefulBmt.beginWork();
            assertEquals(Status.STATUS_NO_TRANSACTION, tm.getStatus()); // Suspended between @Stateful BMT calls
            assertEquals(Status.STATUS_ACTIVE, statefulBmt.commitWork());
            assertEquals(Status.STATUS_NO_TRANSACTION, tm.getStatus());
        }
    }

    @Test
    void cmtAutoStartsTransactionForSessionSynchronizationStatefulBean() {
        try (SeContainer container = newContainer(CmtSyncStatefulBean.class)) {
            CmtSyncStatefulBean bean = container.select(CmtSyncStatefulBean.class).get();
            bean.work();
            assertEquals(List.of("afterBegin", "work", "beforeCompletion", "afterCompletion:true"), bean.log());
        }
    }
}
