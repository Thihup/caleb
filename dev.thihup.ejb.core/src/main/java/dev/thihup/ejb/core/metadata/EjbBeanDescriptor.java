package dev.thihup.ejb.core.metadata;

import dev.thihup.ejb.core.descriptor.EjbJarDescriptor;
import jakarta.annotation.security.DenyAll;
import jakarta.annotation.security.PermitAll;
import jakarta.annotation.security.RolesAllowed;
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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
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
        TimerMetadata timerMetadata,
        SecurityMetadata securityMetadata,
        List<EjbJarDescriptor.ContainerTransactionXml> xmlTransactions,
        List<EjbJarDescriptor.ApplicationExceptionXml> xmlApplicationExceptions,
        List<EjbJarDescriptor.MethodSelector> xmlAsyncMethods
) {

    public enum SecurityPolicyKind {
        PERMIT_ALL,
        DENY_ALL,
        ROLES_ALLOWED
    }

    public record SecurityPolicy(
            SecurityPolicyKind kind,
            Set<String> roles
    ) {
        public static final SecurityPolicy PERMIT_ALL = new SecurityPolicy(SecurityPolicyKind.PERMIT_ALL, Set.of());
        public static final SecurityPolicy DENY_ALL = new SecurityPolicy(SecurityPolicyKind.DENY_ALL, Set.of());

        public SecurityPolicy {
            roles = roles == null ? Set.of() : Set.copyOf(roles);
        }

        public static SecurityPolicy rolesAllowed(Set<String> roles) {
            return new SecurityPolicy(SecurityPolicyKind.ROLES_ALLOWED, roles);
        }
    }

    public record SecurityMetadata(
            SecurityPolicy classPolicy,
            Set<String> declaredRoles,
            String runAsRole,
            List<EjbJarDescriptor.MethodPermissionXml> xmlPermissions,
            List<EjbJarDescriptor.ExcludeListMethodXml> xmlExcluded
    ) {
        public static final SecurityMetadata DEFAULT = new SecurityMetadata(
                SecurityPolicy.PERMIT_ALL, Set.of(), null, List.of(), List.of()
        );
    }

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
        if (xmlTransactions != null && !xmlTransactions.isEmpty()) {
            int bestScore = 0;
            TransactionAttributeType matched = null;
            for (EjbJarDescriptor.ContainerTransactionXml tx : xmlTransactions) {
                int score = tx.method().specificityScore(method);
                if (score >= bestScore && score > 0) {
                    bestScore = score;
                    matched = tx.attribute();
                }
            }
            if (matched != null) {
                return matched;
            }
        }
        if (method != null) {
            TransactionAttribute methodTa = method.getAnnotation(TransactionAttribute.class);
            if (methodTa != null) {
                return methodTa.value();
            }
        }
        return defaultTransactionAttribute;
    }

    public SecurityPolicy resolveSecurityPolicy(Method method) {
        SecurityMetadata sec = securityMetadata != null ? securityMetadata : SecurityMetadata.DEFAULT;
        if (sec.xmlExcluded() != null) {
            for (EjbJarDescriptor.ExcludeListMethodXml excluded : sec.xmlExcluded()) {
                if (excluded.method().matches(method)) {
                    return SecurityPolicy.DENY_ALL;
                }
            }
        }
        if (sec.xmlPermissions() != null && !sec.xmlPermissions().isEmpty()) {
            int bestScore = 0;
            boolean anyUnchecked = false;
            Set<String> roles = new LinkedHashSet<>();
            for (EjbJarDescriptor.MethodPermissionXml perm : sec.xmlPermissions()) {
                int score = perm.method().specificityScore(method);
                if (score == 0) {
                    continue;
                }
                if (score > bestScore) {
                    bestScore = score;
                    anyUnchecked = perm.unchecked();
                    roles.clear();
                    roles.addAll(perm.roles());
                } else if (score == bestScore) {
                    if (perm.unchecked()) {
                        anyUnchecked = true;
                    }
                    roles.addAll(perm.roles());
                }
            }
            if (bestScore > 0) {
                return anyUnchecked ? SecurityPolicy.PERMIT_ALL : SecurityPolicy.rolesAllowed(roles);
            }
        }
        if (method != null) {
            if (method.isAnnotationPresent(DenyAll.class)) {
                return SecurityPolicy.DENY_ALL;
            }
            if (method.isAnnotationPresent(PermitAll.class)) {
                return SecurityPolicy.PERMIT_ALL;
            }
            RolesAllowed rolesAllowed = method.getAnnotation(RolesAllowed.class);
            if (rolesAllowed != null) {
                return SecurityPolicy.rolesAllowed(Set.of(rolesAllowed.value()));
            }
        }
        return sec.classPolicy() != null ? sec.classPolicy() : SecurityPolicy.PERMIT_ALL;
    }

    public boolean isTimeoutMethod(Method method) {
        if (method == null || timerMetadata == null) {
            return false;
        }
        if (method.equals(timerMetadata.timeoutMethod())) {
            return true;
        }
        for (ScheduledMethod scheduled : timerMetadata.scheduledMethods()) {
            if (method.equals(scheduled.method())) {
                return true;
            }
        }
        return false;
    }

    public boolean isAsynchronous(Method method) {
        if (beanClass.isAnnotationPresent(Asynchronous.class)
                || (method != null && method.isAnnotationPresent(Asynchronous.class))) {
            return true;
        }
        if (xmlAsyncMethods != null && method != null) {
            for (EjbJarDescriptor.MethodSelector selector : xmlAsyncMethods) {
                if (selector.matches(method)) {
                    return true;
                }
            }
        }
        return false;
    }

    public boolean isApplicationException(Throwable throwable) {
        if (throwable == null) {
            return false;
        }
        if (findXmlApplicationException(throwable.getClass()) != null) {
            return true;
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
        EjbJarDescriptor.ApplicationExceptionXml xmlAppEx = findXmlApplicationException(throwable.getClass());
        if (xmlAppEx != null) {
            return xmlAppEx.rollback();
        }
        ApplicationException ann = findApplicationException(throwable.getClass());
        return ann != null && ann.rollback();
    }

    private EjbJarDescriptor.ApplicationExceptionXml findXmlApplicationException(Class<?> exClass) {
        if (xmlApplicationExceptions == null || xmlApplicationExceptions.isEmpty()) {
            return null;
        }
        for (EjbJarDescriptor.ApplicationExceptionXml xml : xmlApplicationExceptions) {
            if (exClass.getName().equals(xml.exceptionClass())) {
                return xml;
            }
        }
        for (Class<?> current = exClass.getSuperclass();
             current != null && Throwable.class.isAssignableFrom(current);
             current = current.getSuperclass()) {
            for (EjbJarDescriptor.ApplicationExceptionXml xml : xmlApplicationExceptions) {
                if (xml.inherited() && current.getName().equals(xml.exceptionClass())) {
                    return xml;
                }
            }
        }
        return null;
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
