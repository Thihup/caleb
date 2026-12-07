package dev.thihup.caleb.core.stateful;

import dev.thihup.caleb.core.metadata.EjbBeanDescriptor;
import jakarta.transaction.Transaction;

import java.util.concurrent.locks.ReentrantLock;

/**
 * Per-instance runtime state for an active {@code @Stateful} Enterprise Bean.
 */
public class StatefulInstanceState {

    private final ReentrantLock lock = new ReentrantLock();
    private volatile boolean removed;
    private volatile boolean preDestroyInvoked;
    private volatile boolean passivated;
    private volatile boolean invokedOnce;
    private volatile long lastAccessNanos;
    private volatile Object activeTransactionKey;
    private volatile Transaction bmtTransaction;
    private volatile EjbBeanDescriptor descriptor;

    public StatefulInstanceState(long initialAccessNanos) {
        this.lastAccessNanos = initialAccessNanos;
    }

    public ReentrantLock lock() {
        return lock;
    }

    public boolean isRemoved() {
        return removed;
    }

    public void markRemoved() {
        this.removed = true;
    }

    public boolean markPreDestroyInvoked() {
        synchronized (this) {
            if (preDestroyInvoked) {
                return false;
            }
            preDestroyInvoked = true;
            return true;
        }
    }

    public boolean isPassivated() {
        return passivated;
    }

    public void setPassivated(boolean passivated) {
        this.passivated = passivated;
    }

    public void touch(long nowNanos) {
        this.lastAccessNanos = nowNanos;
        this.invokedOnce = true;
    }

    public boolean isExpired(long timeoutNanos, long nowNanos) {
        if (timeoutNanos < 0) {
            return false;
        }
        if (timeoutNanos == 0) {
            return invokedOnce;
        }
        return (nowNanos - lastAccessNanos) >= timeoutNanos;
    }

    public Object getActiveTransactionKey() {
        return activeTransactionKey;
    }

    public void setActiveTransactionKey(Object activeTransactionKey) {
        this.activeTransactionKey = activeTransactionKey;
    }

    public Transaction getBmtTransaction() {
        return bmtTransaction;
    }

    public void setBmtTransaction(Transaction bmtTransaction) {
        this.bmtTransaction = bmtTransaction;
    }

    public EjbBeanDescriptor getDescriptor() {
        return descriptor;
    }

    public void setDescriptor(EjbBeanDescriptor descriptor) {
        this.descriptor = descriptor;
    }
}
