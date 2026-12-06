package dev.thihup.caleb.core.interceptor;

import dev.thihup.caleb.core.cdi.EjbManaged;
import dev.thihup.caleb.core.cdi.EjbName;
import dev.thihup.caleb.core.cdi.EjbRegistry;
import dev.thihup.caleb.core.metadata.EjbBeanDescriptor;
import dev.thihup.caleb.core.metadata.SessionBeanType;
import dev.thihup.caleb.core.stateful.StatefulInstanceManager;
import dev.thihup.caleb.core.stateful.StatefulInstanceState;
import dev.thihup.caleb.spi.TransactionProvider;
import jakarta.annotation.Priority;
import jakarta.ejb.EJBException;
import jakarta.ejb.EJBTransactionRequiredException;
import jakarta.ejb.EJBTransactionRolledbackException;
import jakarta.ejb.TransactionAttributeType;
import jakarta.ejb.TransactionManagementType;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.spi.AlterableContext;
import jakarta.enterprise.inject.spi.Bean;
import jakarta.enterprise.inject.spi.BeanManager;
import jakarta.inject.Inject;
import jakarta.interceptor.AroundInvoke;
import jakarta.interceptor.Interceptor;
import jakarta.interceptor.InvocationContext;
import jakarta.transaction.Status;
import jakarta.transaction.SystemException;
import jakarta.transaction.Transaction;
import jakarta.transaction.TransactionManager;

/**
 * Enforces Container-Managed (CMT) and Bean-Managed (BMT) transaction semantics
 * and System vs Application exception handling per Jakarta Enterprise Beans 4.0 Spec Chapters 13 & 14.
 */
@EjbManaged
@Interceptor
@Priority(Interceptor.Priority.PLATFORM_BEFORE + 205)
@SuppressWarnings("serial")
public class EjbTransactionInterceptor implements java.io.Serializable {

    private static final long serialVersionUID = 1L;

    private final EjbRegistry registry;
    private final TransactionProvider transactionProvider;
    private final StatefulInstanceManager statefulManager;
    private final BeanManager beanManager;

    @Inject
    public EjbTransactionInterceptor(EjbRegistry registry,
                                     TransactionProvider transactionProvider,
                                     StatefulInstanceManager statefulManager,
                                     BeanManager beanManager) {
        this.registry = registry;
        this.transactionProvider = transactionProvider;
        this.statefulManager = statefulManager;
        this.beanManager = beanManager;
    }

    @AroundInvoke
    public Object aroundInvoke(InvocationContext ctx) throws Exception {
        if (dev.thihup.caleb.core.context.EjbInvocationContext.isDispatchingTimeout(ctx.getTarget(), ctx.getMethod())
                || dev.thihup.caleb.core.context.EjbInvocationContext.isDirectSelfCall(ctx.getTarget())) {
            return ctx.proceed();
        }
        Object target = ctx.getTarget();
        Class<?> targetClass = resolveBeanClass(target.getClass());
        EjbBeanDescriptor descriptor = registry.findByClass(targetClass).orElse(null);

        if (descriptor == null) {
            return ctx.proceed();
        }

        if (isDisallowedRemoveOnNormalScopedStateful(descriptor, ctx.getMethod())) {
            throw new UnsupportedOperationException(
                    "Cannot directly invoke @Remove method " + ctx.getMethod().getName()
                            + " on non-@Dependent @Stateful session bean " + descriptor.ejbName());
        }

        TransactionManager tm = transactionProvider.getTransactionManager();
        if (descriptor.transactionManagement() == TransactionManagementType.BEAN) {
            return invokeBmt(ctx, descriptor, target, tm);
        }
        return invokeCmt(ctx, descriptor, tm);
    }

    private Object invokeBmt(InvocationContext ctx,
                             EjbBeanDescriptor descriptor,
                             Object target,
                             TransactionManager tm) throws Exception {
        Transaction callerTx = hasActiveTx(tm) ? tm.suspend() : null;
        StatefulInstanceState statefulState = descriptor.type() == SessionBeanType.STATEFUL
                ? statefulManager.getOrCreateState(target)
                : null;
        try {
            if (statefulState != null && statefulState.getBmtTransaction() != null) {
                Transaction bmtTx = statefulState.getBmtTransaction();
                statefulState.setBmtTransaction(null);
                tm.resume(bmtTx);
            }

            Object result = ctx.proceed();

            if (hasActiveTx(tm)) {
                if (statefulState != null) {
                    if (statefulState.isRemoved()) {
                        tm.rollback();
                    } else {
                        statefulState.setBmtTransaction(tm.suspend());
                    }
                } else {
                    tm.rollback();
                    throw new EJBException("BMT " + descriptor.type() + " bean " + descriptor.ejbName()
                            + " did not commit or roll back its transaction before method exit");
                }
            }
            return result;
        } catch (Throwable t) {
            if (descriptor.isApplicationException(t)) {
                if (hasActiveTx(tm)) {
                    if (statefulState != null && !statefulState.isRemoved()) {
                        statefulState.setBmtTransaction(tm.suspend());
                    } else {
                        safeRollback(tm);
                    }
                }
                rethrow(t);
                return null;
            }
            // System exception in BMT (Spec 9.3.2): rollback active TX, discard stateful, wrap in EJBException
            if (hasActiveTx(tm)) {
                safeRollback(tm);
            }
            if (statefulState != null) {
                statefulState.markRemoved();
            }
            discardStatelessOnSystemException(descriptor);
            throw (t instanceof EJBException ex) ? ex : new EJBException(asException(t));
        } finally {
            if (callerTx != null) {
                tm.resume(callerTx);
            }
        }
    }

    private Object invokeCmt(InvocationContext ctx,
                             EjbBeanDescriptor descriptor,
                             TransactionManager tm) throws Exception {
        TransactionAttributeType attr = descriptor.resolveTransactionAttribute(ctx.getMethod());
        boolean callerHasTx = hasActiveTx(tm);
        Transaction suspended = null;
        boolean startedTx = false;
        boolean inCallerTx = false;

        switch (attr) {
            case MANDATORY -> {
                if (!callerHasTx) {
                    throw new EJBTransactionRequiredException("Transaction is required for @TransactionAttribute(MANDATORY) on "
                            + descriptor.ejbName() + "." + ctx.getMethod().getName());
                }
                inCallerTx = true;
            }
            case NEVER -> {
                if (callerHasTx) {
                    throw new EJBException("Transaction is not allowed for @TransactionAttribute(NEVER) on "
                            + descriptor.ejbName() + "." + ctx.getMethod().getName());
                }
            }
            case NOT_SUPPORTED -> {
                if (callerHasTx) {
                    suspended = tm.suspend();
                }
            }
            case REQUIRES_NEW -> {
                if (callerHasTx) {
                    suspended = tm.suspend();
                }
                tm.begin();
                startedTx = true;
            }
            case REQUIRED -> {
                if (!callerHasTx) {
                    tm.begin();
                    startedTx = true;
                } else {
                    inCallerTx = true;
                }
            }
            case SUPPORTS -> inCallerTx = callerHasTx;
        }

        try {
            Object result;
            try {
                result = ctx.proceed();
            } catch (Throwable t) {
                if (descriptor.isApplicationException(t)) {
                    if (descriptor.shouldRollbackForApplicationException(t)) {
                        if (startedTx) {
                            safeRollback(tm);
                        } else if (inCallerTx) {
                            safeSetRollbackOnly(tm);
                        }
                    } else if (startedTx) {
                        completeStartedTx(tm);
                    }
                    rethrow(t);
                    return null;
                }

                // System exception (Spec 14.3)
                discardStatelessOnSystemException(descriptor);
                if (startedTx) {
                    safeRollback(tm);
                    throw (t instanceof EJBException ex) ? ex : new EJBException(asException(t));
                }
                if (inCallerTx) {
                    safeSetRollbackOnly(tm);
                    throw (t instanceof EJBTransactionRolledbackException ex)
                            ? ex
                            : new EJBTransactionRolledbackException(
                                    "Transaction rolled back due to system exception", asException(t));
                }
                throw (t instanceof EJBException ex) ? ex : new EJBException(asException(t));
            }

            if (startedTx) {
                try {
                    completeStartedTx(tm);
                } catch (Throwable t) {
                    safeRollback(tm);
                    throw (t instanceof EJBException ex) ? ex : new EJBException(asException(t));
                }
            }
            return result;
        } finally {
            if (suspended != null) {
                tm.resume(suspended);
            }
        }
    }

    private static boolean isDisallowedRemoveOnNormalScopedStateful(
            EjbBeanDescriptor descriptor, java.lang.reflect.Method method) {
        if (descriptor.type() != SessionBeanType.STATEFUL || method == null) {
            return false;
        }
        EjbBeanDescriptor.StatefulMetadata stateful = descriptor.statefulMetadata();
        boolean isRemove = (stateful != null && stateful.findXmlRemoveMethod(method) != null)
                || method.isAnnotationPresent(jakarta.ejb.Remove.class);
        if (!isRemove) {
            return false;
        }
        for (java.lang.annotation.Annotation ann : descriptor.beanClass().getAnnotations()) {
            if (ann.annotationType().isAnnotationPresent(jakarta.enterprise.context.NormalScope.class)) {
                return true;
            }
        }
        return false;
    }

    private void discardStatelessOnSystemException(EjbBeanDescriptor descriptor) {
        if (descriptor.type() != SessionBeanType.STATELESS || beanManager == null) {
            return;
        }
        try {
            var ctx = beanManager.getContext(ApplicationScoped.class);
            if (ctx instanceof AlterableContext alterable) {
                var beans = beanManager.getBeans(descriptor.beanClass(), EjbName.Literal.of(descriptor.ejbName()));
                Bean<?> bean = beanManager.resolve(beans);
                if (bean != null && bean.getScope() == ApplicationScoped.class) {
                    alterable.destroy(bean);
                }
            }
        } catch (RuntimeException ignored) {
            // Best-effort stateless discard
        }
    }

    private static boolean hasActiveTx(TransactionManager tm) throws SystemException {
        return tm != null && tm.getStatus() != Status.STATUS_NO_TRANSACTION;
    }

    private static void completeStartedTx(TransactionManager tm) throws Exception {
        int status = tm.getStatus();
        if (status == Status.STATUS_MARKED_ROLLBACK) {
            tm.rollback();
        } else if (status == Status.STATUS_ACTIVE) {
            tm.commit();
        }
    }

    private static void safeRollback(TransactionManager tm) {
        try {
            if (hasActiveTx(tm)) {
                tm.rollback();
            }
        } catch (SystemException ignored) {
            // Suppress secondary rollback failure
        }
    }

    private static void safeSetRollbackOnly(TransactionManager tm) {
        try {
            if (hasActiveTx(tm)) {
                tm.setRollbackOnly();
            }
        } catch (SystemException ignored) {
            // Suppress secondary rollback-only failure
        }
    }

    private static Exception asException(Throwable t) {
        if (t instanceof Exception ex) {
            return ex;
        }
        return new RuntimeException(t);
    }

    private static void rethrow(Throwable t) throws Exception {
        if (t instanceof Exception ex) {
            throw ex;
        }
        if (t instanceof Error err) {
            throw err;
        }
        throw new EJBException(new RuntimeException(t));
    }

    private static Class<?> resolveBeanClass(Class<?> candidate) {
        return dev.thihup.caleb.core.context.EjbInvocationContext.resolveBeanClass(candidate);
    }
}
