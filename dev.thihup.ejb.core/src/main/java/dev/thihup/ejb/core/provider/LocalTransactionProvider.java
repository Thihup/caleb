package dev.thihup.ejb.core.provider;

import dev.thihup.ejb.spi.TransactionProvider;
import jakarta.transaction.RollbackException;
import jakarta.transaction.Status;
import jakarta.transaction.Synchronization;
import jakarta.transaction.SystemException;
import jakarta.transaction.Transaction;
import jakarta.transaction.TransactionManager;
import jakarta.transaction.TransactionSynchronizationRegistry;
import jakarta.transaction.UserTransaction;

import javax.transaction.xa.XAResource;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Lightweight, self-contained in-memory JTA {@link TransactionProvider} for standalone Servlet/CDI
 * deployments when no external JTA engine (such as Narayana) is configured.
 * Supports nested suspend/resume, rollbackOnly, and {@link Synchronization} callbacks.
 */
public class LocalTransactionProvider implements TransactionProvider {

    private final LocalTransactionManager transactionManager = new LocalTransactionManager();
    private final LocalUserTransaction userTransaction = new LocalUserTransaction(transactionManager);
    private final LocalSyncRegistry syncRegistry = new LocalSyncRegistry(transactionManager);

    public LocalTransactionProvider() {
    }

    @Override
    public int priority() {
        return 0;
    }

    @Override
    public TransactionManager getTransactionManager() {
        return transactionManager;
    }

    @Override
    public UserTransaction getUserTransaction() {
        return userTransaction;
    }

    @Override
    public TransactionSynchronizationRegistry getTransactionSynchronizationRegistry() {
        return syncRegistry;
    }

    private static final class LocalTransaction implements Transaction {
        private final String key = UUID.randomUUID().toString();
        private final List<Synchronization> syncs = new ArrayList<>();
        private final List<Synchronization> interposedSyncs = new ArrayList<>();
        private final Map<Object, Object> resources = new HashMap<>();
        private int status = Status.STATUS_ACTIVE;

        @Override
        public void commit() throws RollbackException, SystemException {
            if (status == Status.STATUS_MARKED_ROLLBACK) {
                rollback();
                throw new RollbackException("Transaction was marked for rollback only");
            }
            if (status != Status.STATUS_ACTIVE) {
                throw new IllegalStateException("Transaction is not active: status=" + status);
            }
            try {
                for (Synchronization sync : syncs) {
                    sync.beforeCompletion();
                }
                for (Synchronization sync : interposedSyncs) {
                    sync.beforeCompletion();
                }
            } catch (RuntimeException ex) {
                setRollbackOnly();
                rollback();
                throw ex;
            }
            if (status == Status.STATUS_MARKED_ROLLBACK) {
                rollback();
                throw new RollbackException("Transaction was marked for rollback during beforeCompletion");
            }
            status = Status.STATUS_COMMITTED;
            notifyAfterCompletion(Status.STATUS_COMMITTED);
        }

        @Override
        public void rollback() throws IllegalStateException, SystemException {
            if (status != Status.STATUS_ACTIVE && status != Status.STATUS_MARKED_ROLLBACK) {
                throw new IllegalStateException("Cannot rollback transaction in status: " + status);
            }
            status = Status.STATUS_ROLLEDBACK;
            notifyAfterCompletion(Status.STATUS_ROLLEDBACK);
        }

        private void notifyAfterCompletion(int finalStatus) {
            for (Synchronization sync : interposedSyncs) {
                sync.afterCompletion(finalStatus);
            }
            for (Synchronization sync : syncs) {
                sync.afterCompletion(finalStatus);
            }
        }

        @Override
        public void setRollbackOnly() {
            if (status == Status.STATUS_ACTIVE) {
                status = Status.STATUS_MARKED_ROLLBACK;
            }
        }

        @Override
        public int getStatus() {
            return status;
        }

        @Override
        public boolean enlistResource(XAResource xaRes) {
            return true;
        }

        @Override
        public boolean delistResource(XAResource xaRes, int flag) {
            return true;
        }

        @Override
        public void registerSynchronization(Synchronization sync) throws RollbackException {
            if (status == Status.STATUS_MARKED_ROLLBACK) {
                throw new RollbackException("Transaction is marked for rollback");
            }
            syncs.add(sync);
        }
    }

    private static final class LocalTransactionManager implements TransactionManager {
        private final ThreadLocal<Deque<LocalTransaction>> current = ThreadLocal.withInitial(ArrayDeque::new);

        @Override
        public void begin() throws jakarta.transaction.NotSupportedException {
            Deque<LocalTransaction> stack = current.get();
            if (!stack.isEmpty()) {
                throw new jakarta.transaction.NotSupportedException("Nested local transactions are not supported");
            }
            stack.push(new LocalTransaction());
        }

        @Override
        public void commit() throws RollbackException, SystemException {
            LocalTransaction tx = currentTx();
            if (tx == null) {
                throw new IllegalStateException("No active transaction on current thread");
            }
            try {
                tx.commit();
            } finally {
                popAndCleanup();
            }
        }

        @Override
        public void rollback() throws IllegalStateException, SystemException {
            LocalTransaction tx = currentTx();
            if (tx == null) {
                throw new IllegalStateException("No active transaction on current thread");
            }
            try {
                tx.rollback();
            } finally {
                popAndCleanup();
            }
        }

        @Override
        public void setRollbackOnly() throws IllegalStateException {
            LocalTransaction tx = currentTx();
            if (tx == null) {
                throw new IllegalStateException("No active transaction on current thread");
            }
            tx.setRollbackOnly();
        }

        @Override
        public int getStatus() {
            LocalTransaction tx = currentTx();
            return tx == null ? Status.STATUS_NO_TRANSACTION : tx.getStatus();
        }

        @Override
        public Transaction getTransaction() {
            return currentTx();
        }

        @Override
        public void setTransactionTimeout(int seconds) {
            // No-op in local provider
        }

        @Override
        public Transaction suspend() {
            Deque<LocalTransaction> stack = current.get();
            if (stack.isEmpty()) {
                return null;
            }
            LocalTransaction suspended = stack.pop();
            if (stack.isEmpty()) {
                current.remove();
            }
            return suspended;
        }

        @Override
        public void resume(Transaction tobj) {
            if (tobj == null) {
                return;
            }
            if (!(tobj instanceof LocalTransaction localTx)) {
                throw new IllegalArgumentException("Unsupported Transaction instance: " + tobj);
            }
            current.get().push(localTx);
        }

        LocalTransaction currentTx() {
            Deque<LocalTransaction> stack = current.get();
            LocalTransaction tx = stack.peek();
            if (tx == null) {
                current.remove();
            }
            return tx;
        }

        private void popAndCleanup() {
            Deque<LocalTransaction> stack = current.get();
            if (!stack.isEmpty()) {
                stack.pop();
            }
            if (stack.isEmpty()) {
                current.remove();
            }
        }
    }

    private static final class LocalUserTransaction implements UserTransaction {
        private final LocalTransactionManager tm;

        private LocalUserTransaction(LocalTransactionManager tm) {
            this.tm = tm;
        }

        @Override
        public void begin() throws jakarta.transaction.NotSupportedException {
            tm.begin();
        }

        @Override
        public void commit() throws RollbackException, SystemException {
            tm.commit();
        }

        @Override
        public void rollback() throws IllegalStateException, SystemException {
            tm.rollback();
        }

        @Override
        public void setRollbackOnly() throws IllegalStateException {
            tm.setRollbackOnly();
        }

        @Override
        public int getStatus() {
            return tm.getStatus();
        }

        @Override
        public void setTransactionTimeout(int seconds) {
            tm.setTransactionTimeout(seconds);
        }
    }

    private static final class LocalSyncRegistry implements TransactionSynchronizationRegistry {
        private final LocalTransactionManager tm;

        private LocalSyncRegistry(LocalTransactionManager tm) {
            this.tm = tm;
        }

        @Override
        public Object getTransactionKey() {
            LocalTransaction tx = tm.currentTx();
            return tx != null ? tx.key : null;
        }

        @Override
        public void putResource(Object key, Object value) {
            LocalTransaction tx = requireTx();
            tx.resources.put(key, value);
        }

        @Override
        public Object getResource(Object key) {
            LocalTransaction tx = requireTx();
            return tx.resources.get(key);
        }

        @Override
        public void registerInterposedSynchronization(Synchronization sync) {
            LocalTransaction tx = requireTx();
            tx.interposedSyncs.add(sync);
        }

        @Override
        public int getTransactionStatus() {
            return tm.getStatus();
        }

        @Override
        public void setRollbackOnly() {
            tm.setRollbackOnly();
        }

        @Override
        public boolean getRollbackOnly() {
            return tm.getStatus() == Status.STATUS_MARKED_ROLLBACK;
        }

        private LocalTransaction requireTx() {
            LocalTransaction tx = tm.currentTx();
            if (tx == null) {
                throw new IllegalStateException("No active transaction");
            }
            return tx;
        }
    }
}
