package dev.thihup.caleb.core.context;

import dev.thihup.caleb.core.cdi.EjbName;
import dev.thihup.caleb.core.cdi.EjbViewProxy;
import dev.thihup.caleb.core.metadata.EjbBeanDescriptor;
import dev.thihup.caleb.core.metadata.SessionBeanType;
import dev.thihup.caleb.spi.NamingProvider;
import dev.thihup.caleb.spi.SecurityContextProvider;
import dev.thihup.caleb.spi.TransactionProvider;
import jakarta.ejb.EJBHome;
import jakarta.ejb.EJBLocalHome;
import jakarta.ejb.EJBLocalObject;
import jakarta.ejb.EJBObject;
import jakarta.ejb.SessionContext;
import jakarta.ejb.TimerService;
import jakarta.ejb.TransactionAttributeType;
import jakarta.ejb.TransactionManagementType;
import jakarta.enterprise.inject.spi.Bean;
import jakarta.enterprise.inject.spi.BeanManager;
import jakarta.transaction.Status;
import jakarta.transaction.SystemException;
import jakarta.transaction.UserTransaction;

import javax.naming.NamingException;
import java.security.Principal;
import java.util.Collections;
import java.util.Map;

/**
 * {@link SessionContext} (and {@link jakarta.ejb.EJBContext}) implementation backed by the
 * configured SPI providers and {@link EjbInvocationContext}.
 */
public class EjbSessionContext implements SessionContext {

    private final TransactionProvider transactionProvider;
    private final SecurityContextProvider securityContextProvider;
    private final NamingProvider namingProvider;
    private final BeanManager beanManager;

    protected EjbSessionContext() {
        this.transactionProvider = null;
        this.securityContextProvider = null;
        this.namingProvider = null;
        this.beanManager = null;
    }

    public EjbSessionContext(TransactionProvider transactionProvider,
                             SecurityContextProvider securityContextProvider,
                             NamingProvider namingProvider,
                             BeanManager beanManager) {
        this.transactionProvider = transactionProvider;
        this.securityContextProvider = securityContextProvider;
        this.namingProvider = namingProvider;
        this.beanManager = beanManager;
    }

    @Override
    public EJBHome getEJBHome() throws IllegalStateException {
        throw new IllegalStateException("EJB 2.x EJBHome is not supported in Jakarta Enterprise Beans Lite");
    }

    @Override
    public EJBLocalHome getEJBLocalHome() throws IllegalStateException {
        throw new IllegalStateException("EJB 2.x EJBLocalHome is not supported in Jakarta Enterprise Beans Lite");
    }

    @Override
    public EJBLocalObject getEJBLocalObject() throws IllegalStateException {
        throw new IllegalStateException("EJB 2.x EJBLocalObject is not supported in Jakarta Enterprise Beans Lite");
    }

    @Override
    public EJBObject getEJBObject() throws IllegalStateException {
        throw new IllegalStateException("EJB 2.x EJBObject is not supported in Jakarta Enterprise Beans Lite");
    }

    @Override
    public Principal getCallerPrincipal() throws IllegalStateException {
        EjbInvocationContext.Frame frame = EjbInvocationContext.current();
        if (frame != null && frame.lifecycleCallback() && frame.descriptor().type() == SessionBeanType.STATELESS) {
            throw new IllegalStateException("getCallerPrincipal() is not allowed in @Stateless lifecycle callbacks (Spec §4.7.2)");
        }
        return securityContextProvider.getCallerPrincipal();
    }

    @Override
    public boolean isCallerInRole(String roleName) throws IllegalStateException {
        String effectiveRole = roleName;
        EjbInvocationContext.Frame frame = EjbInvocationContext.current();
        if (frame != null && frame.lifecycleCallback() && frame.descriptor().type() == SessionBeanType.STATELESS) {
            throw new IllegalStateException("isCallerInRole() is not allowed in @Stateless lifecycle callbacks (Spec §4.7.2)");
        }
        if (frame != null && frame.descriptor().securityMetadata() != null) {
            effectiveRole = frame.descriptor().securityMetadata().resolveRoleLink(roleName);
        }
        return securityContextProvider.isCallerInRole(effectiveRole);
    }

    @Override
    public UserTransaction getUserTransaction() throws IllegalStateException {
        EjbInvocationContext.Frame frame = EjbInvocationContext.current();
        if (frame != null && frame.descriptor().transactionManagement() == TransactionManagementType.CONTAINER) {
            throw new IllegalStateException("getUserTransaction() is only allowed for Bean-Managed Transactions (BMT)");
        }
        return transactionProvider.getUserTransaction();
    }

    @Override
    public void setRollbackOnly() throws IllegalStateException {
        ensureContainerManagedTransaction("setRollbackOnly()");
        try {
            transactionProvider.getTransactionManager().setRollbackOnly();
        } catch (SystemException ex) {
            throw new IllegalStateException("Failed to mark transaction for rollback only", ex);
        }
    }

    @Override
    public boolean getRollbackOnly() throws IllegalStateException {
        ensureContainerManagedTransaction("getRollbackOnly()");
        try {
            int status = transactionProvider.getTransactionManager().getStatus();
            if (status == Status.STATUS_NO_TRANSACTION) {
                throw new IllegalStateException("No active transaction for getRollbackOnly()");
            }
            return status == Status.STATUS_MARKED_ROLLBACK;
        } catch (SystemException ex) {
            throw new IllegalStateException("Failed to inspect transaction status", ex);
        }
    }

    private void ensureContainerManagedTransaction(String methodName) {
        EjbInvocationContext.Frame frame = EjbInvocationContext.current();
        if (frame != null) {
            if (frame.descriptor().transactionManagement() == TransactionManagementType.BEAN) {
                throw new IllegalStateException(methodName + " is not allowed for Bean-Managed Transactions (BMT)");
            }
            if (frame.invokedMethod() != null) {
                TransactionAttributeType attr = frame.descriptor().resolveTransactionAttribute(
                        frame.invokedMethod(), frame.timeoutInvocation());
                if (attr == TransactionAttributeType.SUPPORTS
                        || attr == TransactionAttributeType.NOT_SUPPORTED
                        || attr == TransactionAttributeType.NEVER) {
                    throw new IllegalStateException(methodName
                            + " is not allowed in CMT method with @TransactionAttribute(" + attr + ")");
                }
            }
        }
    }

    @Override
    public TimerService getTimerService() throws IllegalStateException {
        EjbInvocationContext.Frame frame = EjbInvocationContext.current();
        if (frame != null && frame.descriptor().type() == SessionBeanType.STATEFUL) {
            throw new IllegalStateException("TimerService is not supported for @Stateful bean "
                    + frame.descriptor().ejbName());
        }
        Bean<?> bean = beanManager.resolve(beanManager.getBeans(TimerService.class));
        return (TimerService) beanManager.getReference(
                bean, TimerService.class, beanManager.createCreationalContext(bean));
    }

    @Override
    public Object lookup(String name) throws IllegalArgumentException {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Lookup name must not be null or blank");
        }
        EjbInvocationContext.Frame frame = EjbInvocationContext.current();
        if (frame != null) {
            String ejbName = frame.descriptor().ejbName();
            String scopedCandidate = null;
            if (name.startsWith("java:comp/env/")) {
                scopedCandidate = "caleb:comp/" + ejbName + "/env/" + name.substring("java:comp/env/".length());
            } else if (!name.startsWith("java:")) {
                String normalized = name.startsWith("/") ? name.substring(1) : name;
                scopedCandidate = "caleb:comp/" + ejbName + "/env/" + normalized;
            }
            if (scopedCandidate != null) {
                try {
                    return namingProvider.lookup(scopedCandidate);
                } catch (NamingException ignored) {
                    // Fall through to shared namespace lookup
                }
            }
        }
        try {
            return namingProvider.lookup(name);
        } catch (NamingException primaryEx) {
            if (name.startsWith("java:")) {
                try {
                    return new javax.naming.InitialContext().lookup(name);
                } catch (NamingException ignored) {
                    // Fall through to IllegalArgumentException
                }
            } else {
                String normalized = name.startsWith("/") ? name.substring(1) : name;
                for (String candidate : new String[]{
                        "java:comp/env/" + normalized,
                        "java:comp/" + normalized,
                        "java:module/" + normalized
                }) {
                    try {
                        return namingProvider.lookup(candidate);
                    } catch (NamingException ignored) {
                        // Try next namespace candidate
                    }
                }
            }
            throw new IllegalArgumentException("JNDI lookup failed for name: " + name, primaryEx);
        }
    }

    @Override
    public Map<String, Object> getContextData() {
        EjbInvocationContext.Frame frame = EjbInvocationContext.current();
        return frame != null ? frame.contextData() : Collections.emptyMap();
    }

    @Override
    public <T> T getBusinessObject(Class<T> businessInterface) throws IllegalStateException {
        if (businessInterface == null) {
            throw new IllegalStateException("businessInterface must not be null");
        }
        EjbInvocationContext.Frame frame = EjbInvocationContext.current();
        if (frame == null) {
            throw new IllegalStateException("No active EJB invocation on current thread");
        }
        EjbBeanDescriptor descriptor = frame.descriptor();
        boolean validView = descriptor.localInterfaces().contains(businessInterface)
                || (descriptor.noInterfaceView() && businessInterface == descriptor.beanClass());
        if (!validView) {
            throw new IllegalStateException("Class " + businessInterface.getName()
                    + " is not a business view of EJB " + descriptor.ejbName());
        }
        Object reference;
        if (descriptor.type() == SessionBeanType.STATEFUL && frame.target() != null) {
            reference = frame.target();
        } else {
            Bean<?> bean = beanManager.resolve(beanManager.getBeans(
                    descriptor.beanClass(), EjbName.Literal.of(descriptor.ejbName())));
            reference = beanManager.getReference(bean, descriptor.beanClass(), beanManager.createCreationalContext(bean));
        }
        return EjbViewProxy.wrapIfInterface(descriptor, businessInterface, reference);
    }

    @Override
    public Class<?> getInvokedBusinessInterface() throws IllegalStateException {
        EjbInvocationContext.Frame frame = EjbInvocationContext.current();
        if (frame == null || frame.invokedBusinessInterface() == null) {
            throw new IllegalStateException("No active EJB invocation on current thread");
        }
        return frame.invokedBusinessInterface();
    }

    @Override
    public boolean wasCancelCalled() throws IllegalStateException {
        EjbInvocationContext.Frame frame = EjbInvocationContext.current();
        if (frame == null || !frame.asyncInvocation()) {
            throw new IllegalStateException("wasCancelCalled() may only be called from an @Asynchronous method");
        }
        return frame.cancelCalled().get();
    }
}
