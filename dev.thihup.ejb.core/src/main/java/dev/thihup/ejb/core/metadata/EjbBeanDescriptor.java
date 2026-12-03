package dev.thihup.ejb.core.metadata;

import jakarta.ejb.ConcurrencyManagementType;
import jakarta.ejb.LockType;
import jakarta.ejb.TransactionAttributeType;
import jakarta.ejb.TransactionManagementType;

import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Immutable metadata descriptor for a discovered Session Bean in EJB Lite.
 */
public record EjbBeanDescriptor(
        Class<?> beanClass,
        String ejbName,
        SessionBeanType type,
        boolean startup,
        List<String> dependsOn,
        ConcurrencyManagementType concurrencyManagement,
        LockType defaultLock,
        long defaultAccessTimeout,
        TimeUnit defaultAccessTimeoutUnit,
        TransactionManagementType transactionManagement,
        TransactionAttributeType defaultTransactionAttribute,
        List<Class<?>> localInterfaces,
        boolean noInterfaceView
) {

    public LockType resolveLockType(Method method) {
        if (method != null) {
            jakarta.ejb.Lock methodLock = method.getAnnotation(jakarta.ejb.Lock.class);
            if (methodLock != null) {
                return methodLock.value();
            }
        }
        return defaultLock;
    }

    public long resolveAccessTimeoutNanos(Method method) {
        if (method != null) {
            jakarta.ejb.AccessTimeout methodTimeout = method.getAnnotation(jakarta.ejb.AccessTimeout.class);
            if (methodTimeout != null) {
                return toNanos(methodTimeout.value(), methodTimeout.unit());
            }
        }
        return toNanos(defaultAccessTimeout, defaultAccessTimeoutUnit);
    }

    private static long toNanos(long value, TimeUnit unit) {
        if (value < 0) {
            return -1L;
        }
        if (value == 0) {
            return 0L;
        }
        return unit.toNanos(value);
    }
}
