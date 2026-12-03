package dev.thihup.ejb.core.metadata;

import jakarta.ejb.ApplicationException;
import jakarta.ejb.Asynchronous;
import jakarta.ejb.ConcurrencyManagementType;
import jakarta.ejb.LockType;
import jakarta.ejb.Schedule;
import jakarta.ejb.TransactionAttribute;
import jakarta.ejb.TransactionAttributeType;
import jakarta.ejb.TransactionManagementType;

import java.lang.reflect.Method;
import java.rmi.RemoteException;
import java.util.ArrayList;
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
        boolean noInterfaceView,
        StatefulMetadata statefulMetadata,
        TimerMetadata timerMetadata
) {

    public record ScheduledMethod(
            Method method,
            Schedule schedule
    ) {
    }

    public record TimerMetadata(
            Method timeoutMethod,
            List<ScheduledMethod> scheduledMethods
    ) {
        public boolean hasTimers() {
            return timeoutMethod != null || !scheduledMethods.isEmpty();
        }
    }

    public record StatefulMetadata(
            boolean passivationCapable,
            long statefulTimeoutNanos,
            List<Method> prePassivateMethods,
            List<Method> postActivateMethods,
            List<Method> preDestroyMethods,
            boolean implementsSessionSynchronization,
            Method afterBeginMethod,
            Method beforeCompletionMethod,
            Method afterCompletionMethod
    ) {
        public boolean hasSessionSynchronization() {
            return implementsSessionSynchronization
                    || afterBeginMethod != null
                    || beforeCompletionMethod != null
                    || afterCompletionMethod != null;
        }
    }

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

    public TransactionAttributeType resolveTransactionAttribute(Method method) {
        if (method != null) {
            TransactionAttribute methodTa = method.getAnnotation(TransactionAttribute.class);
            if (methodTa != null) {
                return methodTa.value();
            }
        }
        return defaultTransactionAttribute;
    }

    public boolean isAsynchronous(Method method) {
        return beanClass.isAnnotationPresent(Asynchronous.class)
                || (method != null && method.isAnnotationPresent(Asynchronous.class));
    }

    public boolean isApplicationException(Throwable throwable) {
        if (throwable == null) {
            return false;
        }
        if (findApplicationException(throwable.getClass()) != null) {
            return true;
        }
        return !(throwable instanceof RuntimeException)
                && !(throwable instanceof Error)
                && !(throwable instanceof RemoteException);
    }

    public boolean shouldRollbackForApplicationException(Throwable throwable) {
        if (throwable == null) {
            return false;
        }
        ApplicationException ann = findApplicationException(throwable.getClass());
        return ann != null && ann.rollback();
    }

    private static ApplicationException findApplicationException(Class<?> exClass) {
        ApplicationException direct = exClass.getAnnotation(ApplicationException.class);
        if (direct != null) {
            return direct;
        }
        for (Class<?> current = exClass.getSuperclass();
             current != null && Throwable.class.isAssignableFrom(current);
             current = current.getSuperclass()) {
            ApplicationException inherited = current.getAnnotation(ApplicationException.class);
            if (inherited != null && inherited.inherited()) {
                return inherited;
            }
        }
        return null;
    }

    public List<Class<?>> allClientViews() {
        List<Class<?>> views = new ArrayList<>(localInterfaces.size() + 1);
        views.addAll(localInterfaces);
        if (noInterfaceView && !views.contains(beanClass)) {
            views.add(beanClass);
        }
        return List.copyOf(views);
    }

    public boolean isValidView(Class<?> viewClass) {
        if (viewClass == null) {
            return false;
        }
        if (noInterfaceView && viewClass.isAssignableFrom(beanClass)
                && (viewClass == beanClass || viewClass == Object.class || localInterfaces.isEmpty())) {
            return true;
        }
        return localInterfaces.contains(viewClass)
                || (noInterfaceView && viewClass == beanClass);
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
