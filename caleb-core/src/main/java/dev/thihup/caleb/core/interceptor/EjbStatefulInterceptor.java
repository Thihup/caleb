package dev.thihup.caleb.core.interceptor;

import dev.thihup.caleb.core.cdi.EjbManaged;
import dev.thihup.caleb.core.cdi.EjbRegistry;
import dev.thihup.caleb.core.metadata.EjbBeanDescriptor;
import dev.thihup.caleb.core.metadata.SessionBeanType;
import dev.thihup.caleb.core.stateful.StatefulInstanceManager;
import dev.thihup.caleb.core.stateful.StatefulInstanceState;
import dev.thihup.caleb.spi.TransactionProvider;
import jakarta.annotation.Priority;
import jakarta.ejb.ConcurrentAccessException;
import jakarta.ejb.ConcurrentAccessTimeoutException;
import jakarta.ejb.EJBException;
import jakarta.ejb.NoSuchEJBException;
import jakarta.ejb.Remove;
import jakarta.ejb.SessionSynchronization;
import jakarta.ejb.TransactionManagementType;
import jakarta.inject.Inject;
import jakarta.interceptor.AroundInvoke;
import jakarta.interceptor.Interceptor;
import jakarta.interceptor.InvocationContext;
import jakarta.transaction.Status;
import jakarta.transaction.Synchronization;
import jakarta.transaction.TransactionSynchronizationRegistry;

import java.lang.reflect.Method;
import java.rmi.RemoteException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Manages {@code @Stateful} Session Bean serialized concurrency, {@code @Remove},
 * {@code @StatefulTimeout}, passivation/activation callbacks, and {@link SessionSynchronization}.
 */
@EjbManaged
@Interceptor
@Priority(Interceptor.Priority.PLATFORM_BEFORE + 210)
@SuppressWarnings("serial")
public class EjbStatefulInterceptor implements java.io.Serializable {

    private static final long serialVersionUID = 1L;

    private final EjbRegistry registry;
    private final StatefulInstanceManager statefulManager;
    private final TransactionProvider transactionProvider;

    @Inject
    public EjbStatefulInterceptor(EjbRegistry registry,
                                  StatefulInstanceManager statefulManager,
                                  TransactionProvider transactionProvider) {
        this.registry = registry;
        this.statefulManager = statefulManager;
        this.transactionProvider = transactionProvider;
    }

    @AroundInvoke
    public Object aroundInvoke(InvocationContext ctx) throws Exception {
        if (dev.thihup.caleb.core.context.EjbInvocationContext.isDispatchingTimeout(ctx.getTarget(), ctx.getMethod())
                || dev.thihup.caleb.core.context.EjbInvocationContext.isDirectSelfCall(ctx.getTarget())) {
            return ctx.proceed();
        }
        Object target = ctx.getTarget();
        Class<?> targetClass = resolveBeanClass(target.getClass());
        EjbBeanDescriptor invokedDesc = dev.thihup.caleb.core.context.EjbInvocationContext.currentInvokedDescriptor();
        EjbBeanDescriptor descriptor = (invokedDesc != null && invokedDesc.beanClass().equals(targetClass))
                ? invokedDesc
                : registry.findForInstance(target, targetClass).orElse(null);

        if (descriptor == null || descriptor.type() != SessionBeanType.STATEFUL) {
            return ctx.proceed();
        }

        EjbBeanDescriptor.StatefulMetadata stateful = descriptor.statefulMetadata();
        StatefulInstanceState state = statefulManager.getOrCreateState(target);
        statefulManager.trackForEviction(state, descriptor);
        if (state.isRemoved()) {
            throw new NoSuchEJBException("Stateful session bean " + descriptor.ejbName() + " has already been removed");
        }

        Method method = ctx.getMethod();
        ReentrantLock lock = acquireInstanceLock(descriptor, state, method);
        try {
            if (state.isRemoved()) {
                throw new NoSuchEJBException("Stateful session bean " + descriptor.ejbName() + " has already been removed");
            }

            if (stateful != null && state.isExpired(stateful.statefulTimeoutNanos(), System.nanoTime())) {
                statefulManager.destroyInstance(target, state, descriptor, true);
                throw new NoSuchEJBException("Stateful session bean " + descriptor.ejbName() + " timed out");
            }

            if (state.isPassivated()) {
                if (stateful != null) {
                    statefulManager.invokeLifecycleCallbacks(target, stateful.postActivateMethods());
                }
                state.setPassivated(false);
            }

            if (descriptor.transactionManagement() == TransactionManagementType.CONTAINER
                    && stateful != null && stateful.hasSessionSynchronization()) {
                try {
                    enlistSessionSynchronizationIfActive(target, state, descriptor, stateful);
                } catch (Throwable t) {
                    statefulManager.destroyInstance(target, state, descriptor, false);
                    if (t instanceof Exception ex) {
                        throw ex;
                    }
                    if (t instanceof Error err) {
                        throw err;
                    }
                    throw new EJBException(new RuntimeException(t));
                }
            }

            try {
                Object result = ctx.proceed();
                if (isRemoveMethod(descriptor, method)) {
                    statefulManager.destroyInstance(target, state, descriptor, true);
                } else {
                    state.touch(System.nanoTime());
                }
                return result;
            } catch (Throwable t) {
                handleException(target, state, descriptor, method, t);
                if (t instanceof Exception ex) {
                    throw ex;
                }
                if (t instanceof Error err) {
                    throw err;
                }
                throw new EJBException(new RuntimeException(t));
            }
        } finally {
            lock.unlock();
        }
    }

    private ReentrantLock acquireInstanceLock(EjbBeanDescriptor descriptor,
                                              StatefulInstanceState state,
                                              Method method) {
        ReentrantLock lock = state.lock();
        long timeoutNanos = descriptor.resolveAccessTimeoutNanos(method);
        if (timeoutNanos < 0) {
            lock.lock();
            return lock;
        }
        if (timeoutNanos == 0) {
            if (!lock.tryLock()) {
                throw new ConcurrentAccessException("Concurrent access denied on @Stateful "
                        + descriptor.ejbName() + "." + method.getName());
            }
            return lock;
        }
        boolean acquired;
        try {
            acquired = lock.tryLock(timeoutNanos, TimeUnit.NANOSECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ConcurrentAccessTimeoutException("Interrupted waiting for @Stateful " + descriptor.ejbName());
        }
        if (!acquired) {
            throw new ConcurrentAccessTimeoutException("Timed out waiting for concurrent access on @Stateful "
                    + descriptor.ejbName() + "." + method.getName());
        }
        return lock;
    }

    private void enlistSessionSynchronizationIfActive(Object target,
                                                      StatefulInstanceState state,
                                                      EjbBeanDescriptor descriptor,
                                                      EjbBeanDescriptor.StatefulMetadata stateful) {
        TransactionSynchronizationRegistry syncRegistry = transactionProvider.getTransactionSynchronizationRegistry();
        if (syncRegistry == null) {
            return;
        }
        int status = syncRegistry.getTransactionStatus();
        if (status != Status.STATUS_ACTIVE) {
            return;
        }
        Object txKey = syncRegistry.getTransactionKey();
        if (txKey == null || txKey.equals(state.getActiveTransactionKey())) {
            return;
        }

        state.setActiveTransactionKey(txKey);
        Synchronization sessionSync = new Synchronization() {
            @Override
            public void beforeCompletion() {
                try {
                    invokeBeforeCompletion(target, stateful);
                } catch (Throwable t) {
                    statefulManager.destroyInstance(target, state, descriptor, false);
                    throw t;
                }
            }

            @Override
            public void afterCompletion(int completionStatus) {
                try {
                    invokeAfterCompletion(target, stateful, completionStatus == Status.STATUS_COMMITTED);
                } finally {
                    state.setActiveTransactionKey(null);
                }
            }
        };
        boolean registeredRegular = false;
        try {
            var tm = transactionProvider.getTransactionManager();
            var tx = tm != null ? tm.getTransaction() : null;
            if (tx != null) {
                tx.registerSynchronization(sessionSync);
                registeredRegular = true;
            }
        } catch (Exception ignored) {
            // Fall back to interposed synchronization
        }
        if (!registeredRegular) {
            syncRegistry.registerInterposedSynchronization(sessionSync);
        }
        invokeAfterBegin(target, stateful);
    }

    private void invokeAfterBegin(Object target, EjbBeanDescriptor.StatefulMetadata stateful) {
        if (target instanceof SessionSynchronization sync) {
            try {
                sync.afterBegin();
            } catch (RemoteException ex) {
                throw new EJBException(ex);
            }
        } else if (stateful.afterBeginMethod() != null) {
            statefulManager.invokeMethod(target, stateful.afterBeginMethod());
        }
    }

    private void invokeBeforeCompletion(Object target, EjbBeanDescriptor.StatefulMetadata stateful) {
        if (target instanceof SessionSynchronization sync) {
            try {
                sync.beforeCompletion();
            } catch (RemoteException ex) {
                throw new EJBException(ex);
            }
        } else if (stateful.beforeCompletionMethod() != null) {
            statefulManager.invokeMethod(target, stateful.beforeCompletionMethod());
        }
    }

    private void invokeAfterCompletion(Object target, EjbBeanDescriptor.StatefulMetadata stateful, boolean committed) {
        if (target instanceof SessionSynchronization sync) {
            try {
                sync.afterCompletion(committed);
            } catch (RemoteException ex) {
                throw new EJBException(ex);
            }
        } else if (stateful.afterCompletionMethod() != null) {
            statefulManager.invokeMethod(target, stateful.afterCompletionMethod(), committed);
        }
    }

    private void handleException(Object target,
                                 StatefulInstanceState state,
                                 EjbBeanDescriptor descriptor,
                                 Method method,
                                 Throwable throwable) {
        boolean isRemove = isRemoveMethod(descriptor, method);
        boolean retainIfException = isRetainIfException(descriptor, method);
        boolean appException = descriptor.isApplicationException(throwable);
        if (!appException) {
            // System exception: discard stateful instance without calling @PreDestroy (Spec 4.6.3)
            statefulManager.destroyInstance(target, state, descriptor, false);
        } else if (isRemove && !retainIfException) {
            // @Remove(retainIfException = false) removes the instance and invokes @PreDestroy
            statefulManager.destroyInstance(target, state, descriptor, true);
        } else {
            state.touch(System.nanoTime());
        }
    }

    private static boolean isRemoveMethod(EjbBeanDescriptor descriptor, Method method) {
        if (method == null) {
            return false;
        }
        EjbBeanDescriptor.StatefulMetadata stateful = descriptor.statefulMetadata();
        if (stateful != null && stateful.findXmlRemoveMethod(method) != null) {
            return true;
        }
        return method.isAnnotationPresent(Remove.class);
    }

    private static boolean isRetainIfException(EjbBeanDescriptor descriptor, Method method) {
        if (method == null) {
            return false;
        }
        EjbBeanDescriptor.StatefulMetadata stateful = descriptor.statefulMetadata();
        if (stateful != null) {
            var xmlRemove = stateful.findXmlRemoveMethod(method);
            if (xmlRemove != null) {
                return xmlRemove.retainIfException();
            }
        }
        Remove removeAnn = method.getAnnotation(Remove.class);
        return removeAnn != null && removeAnn.retainIfException();
    }

    private static Class<?> resolveBeanClass(Class<?> candidate) {
        return dev.thihup.caleb.core.context.EjbInvocationContext.resolveBeanClass(candidate);
    }
}
