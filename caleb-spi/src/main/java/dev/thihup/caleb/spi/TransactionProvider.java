package dev.thihup.caleb.spi;

import jakarta.transaction.TransactionManager;
import jakarta.transaction.TransactionSynchronizationRegistry;
import jakarta.transaction.UserTransaction;

/**
 * Service Provider Interface supplying JTA transaction primitives for Container-Managed (CMT)
 * and Bean-Managed (BMT) Enterprise Beans.
 */
public interface TransactionProvider {

    int priority();

    TransactionManager getTransactionManager();

    UserTransaction getUserTransaction();

    TransactionSynchronizationRegistry getTransactionSynchronizationRegistry();
}
