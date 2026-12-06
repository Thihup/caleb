package dev.thihup.caleb.core.interceptor;

import dev.thihup.caleb.core.cdi.EjbManaged;
import dev.thihup.caleb.core.cdi.EjbRegistry;
import dev.thihup.caleb.core.metadata.EjbBeanDescriptor;
import dev.thihup.caleb.spi.SecurityContextProvider;
import jakarta.annotation.Priority;
import jakarta.ejb.EJBAccessException;
import jakarta.inject.Inject;
import jakarta.interceptor.AroundInvoke;
import jakarta.interceptor.Interceptor;
import jakarta.interceptor.InvocationContext;

/**
 * Enforces declarative Jakarta Enterprise Beans security policies ({@code @RolesAllowed},
 * {@code @PermitAll}, {@code @DenyAll}, XML {@code method-permission} / {@code exclude-list})
 * and {@code @RunAs} identity propagation (Spec Chapter 17).
 */
@EjbManaged
@Interceptor
@Priority(Interceptor.Priority.PLATFORM_BEFORE + 195)
@SuppressWarnings("serial")
public class EjbSecurityInterceptor implements java.io.Serializable {

    private static final long serialVersionUID = 1L;

    private final EjbRegistry registry;
    private final SecurityContextProvider securityContextProvider;

    @Inject
    public EjbSecurityInterceptor(EjbRegistry registry, SecurityContextProvider securityContextProvider) {
        this.registry = registry;
        this.securityContextProvider = securityContextProvider;
    }

    @AroundInvoke
    public Object aroundInvoke(InvocationContext ctx) throws Exception {
        if (dev.thihup.caleb.core.context.EjbInvocationContext.isDispatchingTimeout(ctx.getTarget(), ctx.getMethod())
                || dev.thihup.caleb.core.context.EjbInvocationContext.isDirectSelfCall(ctx.getTarget())) {
            return ctx.proceed();
        }
        Class<?> targetClass = resolveBeanClass(ctx.getTarget().getClass());
        EjbBeanDescriptor invokedDesc = dev.thihup.caleb.core.context.EjbInvocationContext.currentInvokedDescriptor();
        EjbBeanDescriptor descriptor = (invokedDesc != null && invokedDesc.beanClass().equals(targetClass))
                ? invokedDesc
                : registry.findForInstance(ctx.getTarget(), targetClass).orElse(null);
        if (descriptor == null) {
            return ctx.proceed();
        }

        if (!descriptor.isTimeoutMethod(ctx.getMethod())) {
            enforceSecurityPolicy(descriptor, descriptor.resolveSecurityPolicy(ctx.getMethod()), ctx.getMethod().getName());
        }

        EjbBeanDescriptor.SecurityMetadata sec = descriptor.securityMetadata();
        String runAsRole = sec != null ? sec.runAsRole() : null;
        if (runAsRole != null && !runAsRole.isBlank()) {
            AutoCloseable handle = securityContextProvider.pushRunAs(runAsRole);
            try {
                return ctx.proceed();
            } finally {
                handle.close();
            }
        }

        return ctx.proceed();
    }

    private void enforceSecurityPolicy(EjbBeanDescriptor descriptor,
                                       EjbBeanDescriptor.SecurityPolicy policy,
                                       String methodName) {
        if (policy == null || policy.kind() == EjbBeanDescriptor.SecurityPolicyKind.PERMIT_ALL) {
            return;
        }
        if (policy.kind() == EjbBeanDescriptor.SecurityPolicyKind.DENY_ALL) {
            throw new EJBAccessException("Access denied to " + descriptor.ejbName() + "." + methodName
                    + " (@DenyAll / exclude-list)");
        }
        for (String role : policy.roles()) {
            if (securityContextProvider.isCallerInRole(role)) {
                return;
            }
        }
        throw new EJBAccessException("Caller is not authorized to invoke " + descriptor.ejbName()
                + "." + methodName + "; required one of roles " + policy.roles());
    }

    private static Class<?> resolveBeanClass(Class<?> candidate) {
        return dev.thihup.caleb.core.context.EjbInvocationContext.resolveBeanClass(candidate);
    }
}
