package dev.thihup.caleb.core.provider;

import dev.thihup.caleb.spi.TransactionProvider;
import jakarta.transaction.RollbackException;
import jakarta.transaction.Status;
import jakarta.transaction.Synchronization;
import jakarta.transaction.SystemException;
import jakarta.transaction.Transaction;
import jakarta.transaction.TransactionManager;
import jakarta.transaction.TransactionSynchronizationRegistry;
import jakarta.transaction.UserTransaction;

import javax.transaction.xa.XAException;
import javax.transaction.xa.XAResource;
import javax.transaction.xa.Xid;
import java.nio.charset.StandardCharsets;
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

    private static final class LocalXid implements Xid {
        private final byte[] globalTxId;
        private final byte[] branchQualifier = new byte[]{1};

        private LocalXid(String key) {
            this.globalTxId = key.getBytes(StandardCharsets.UTF_8);
        }

        @Override
        public int getFormatId() {
            return 1;
        }

        @Override
        public byte[] getGlobalTransactionId() {
            return globalTxId.clone();
        }

        @Override
        public byte[] getBranchQualifier() {
            return branchQualifier.clone();
        }
    }

    private static final class LocalTransaction implements Transaction {
        private final String key = UUID.randomUUID().toString();
        private final Xid xid = new LocalXid(key);
        private final List<Synchronization> syncs = new ArrayList<>();
        private final List<Synchronization> interposedSyncs = new ArrayList<>();
        private final List<XAResource> xaResources = new ArrayList<>();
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
                for (int i = 0; i < syncs.size(); i++) {
                    syncs.get(i).beforeCompletion();
                }
                for (int i = 0; i < interposedSyncs.size(); i++) {
                    interposedSyncs.get(i).beforeCompletion();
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
            List<XAResource> enlisted = List.copyOf(xaResources);
            for (int i = 0; i < enlisted.size(); i++) {
                XAResource xaRes = enlisted.get(i);
                try {
                    xaRes.end(xid, XAResource.TMSUCCESS);
                    xaRes.commit(xid, true);
                } catch (XAException ex) {
                    for (int j = i + 1; j < enlisted.size(); j++) {
                        rollbackResourceQuietly(enlisted.get(j));
                    }
                    status = Status.STATUS_ROLLEDBACK;
                    notifyAfterCompletion(Status.STATUS_ROLLEDBACK);
                    RollbackException rb = new RollbackException("XA resource commit failed: " + ex.getMessage());
                    rb.initCause(ex);
                    throw rb;
                }
            }
            status = Status.STATUS_COMMITTED;
            notifyAfterCompletion(Status.STATUS_COMMITTED);
        }

        @Override
        public void rollback() throws IllegalStateException, SystemException {
            if (status != Status.STATUS_ACTIVE && status != Status.STATUS_MARKED_ROLLBACK) {
                throw new IllegalStateException("Cannot rollback transaction in status: " + status);
            }
            for (XAResource xaRes : List.copyOf(xaResources)) {
                rollbackResourceQuietly(xaRes);
            }
            status = Status.STATUS_ROLLEDBACK;
            notifyAfterCompletion(Status.STATUS_ROLLEDBACK);
        }

        private void rollbackResourceQuietly(XAResource xaRes) {
            try {
                xaRes.end(xid, XAResource.TMFAIL);
            } catch (XAException ignored) {
                // Best-effort XA end before rollback
            }
            try {
                xaRes.rollback(xid);
            } catch (XAException ignored) {
                // Best-effort XA rollback
            }
        }

        private void notifyAfterCompletion(int finalStatus) {
            for (Synchronization sync : List.copyOf(interposedSyncs)) {
                sync.afterCompletion(finalStatus);
            }
            for (Synchronization sync : List.copyOf(syncs)) {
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
        public boolean enlistResource(XAResource xaRes) throws RollbackException, SystemException {
            if (xaRes == null) {
                return false;
            }
            if (status == Status.STATUS_MARKED_ROLLBACK) {
                throw new RollbackException("Transaction is marked for rollback");
            }
            if (!xaResources.contains(xaRes)) {
                try {
                    xaRes.start(xid, XAResource.TMNOFLAGS);
                } catch (XAException ex) {
                    SystemException sysEx = new SystemException("Failed to start XAResource: " + ex.getMessage());
                    sysEx.initCause(ex);
                    throw sysEx;
                }
                xaResources.add(xaRes);
            }
            return true;
        }

        @Override
        public boolean delistResource(XAResource xaRes, int flag) {
            if (xaRes == null) {
                return false;
            }
            try {
                xaRes.end(xid, flag);
            } catch (XAException ignored) {
                return false;
            }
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
