package dev.thihup.caleb.core.metadata;

import dev.thihup.caleb.core.descriptor.EjbJarDescriptor;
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
        List<EjbJarDescriptor.MethodSelector> xmlAsyncMethods,
        List<EjbJarDescriptor.ConcurrentMethodXml> xmlConcurrentMethods
) {
    public EjbBeanDescriptor(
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
            List<EjbJarDescriptor.MethodSelector> xmlAsyncMethods) {
        this(beanClass, ejbName, type, startup, dependsOn, concurrencyManagement, defaultLock,
                defaultAccessTimeout, defaultAccessTimeoutUnit, transactionManagement,
                defaultTransactionAttribute, localInterfaces, noInterfaceView, statefulMetadata,
                timerMetadata, securityMetadata, xmlTransactions, xmlApplicationExceptions,
                xmlAsyncMethods, List.of());
    }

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
            List<EjbJarDescriptor.ExcludeListMethodXml> xmlExcluded,
            java.util.Map<String, String> securityRoleRefs
    ) {
        public SecurityMetadata(
                SecurityPolicy classPolicy,
                Set<String> declaredRoles,
                String runAsRole,
                List<EjbJarDescriptor.MethodPermissionXml> xmlPermissions,
                List<EjbJarDescriptor.ExcludeListMethodXml> xmlExcluded) {
            this(classPolicy, declaredRoles, runAsRole, xmlPermissions, xmlExcluded, java.util.Map.of());
        }

        public SecurityMetadata {
            securityRoleRefs = securityRoleRefs == null ? java.util.Map.of() : java.util.Map.copyOf(securityRoleRefs);
        }

        public String resolveRoleLink(String roleName) {
            if (roleName == null) {
                return null;
            }
            return securityRoleRefs.getOrDefault(roleName, roleName);
        }

        public static final SecurityMetadata DEFAULT = new SecurityMetadata(
                SecurityPolicy.PERMIT_ALL, Set.of(), null, List.of(), List.of(), java.util.Map.of()
        );
    }

    public record ScheduledMethod(
            Method method,
            Schedule schedule,
            EjbJarDescriptor.TimerXml xmlTimer
    ) {
        public ScheduledMethod(Method method, Schedule schedule) {
            this(method, schedule, null);
        }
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
            Method afterCompletionMethod,
            List<EjbJarDescriptor.RemoveMethodXml> xmlRemoveMethods
    ) {
        public StatefulMetadata(
                boolean passivationCapable,
                long statefulTimeoutNanos,
                List<Method> prePassivateMethods,
                List<Method> postActivateMethods,
                List<Method> preDestroyMethods,
                boolean implementsSessionSynchronization,
                Method afterBeginMethod,
                Method beforeCompletionMethod,
                Method afterCompletionMethod) {
            this(passivationCapable, statefulTimeoutNanos, prePassivateMethods, postActivateMethods,
                    preDestroyMethods, implementsSessionSynchronization, afterBeginMethod,
                    beforeCompletionMethod, afterCompletionMethod, List.of());
        }

        public StatefulMetadata {
            xmlRemoveMethods = xmlRemoveMethods == null ? List.of() : List.copyOf(xmlRemoveMethods);
        }

        public boolean hasSessionSynchronization() {
            return implementsSessionSynchronization
                    || afterBeginMethod != null
                    || beforeCompletionMethod != null
                    || afterCompletionMethod != null;
        }

        public EjbJarDescriptor.RemoveMethodXml findXmlRemoveMethod(Method method) {
            if (method == null || xmlRemoveMethods == null) {
                return null;
            }
            for (EjbJarDescriptor.RemoveMethodXml rm : xmlRemoveMethods) {
                if (rm.beanMethod().matches(method)) {
                    return rm;
                }
            }
            return null;
        }
    }

    public LockType resolveLockType(Method method) {
        if (xmlConcurrentMethods != null && !xmlConcurrentMethods.isEmpty()) {
            int bestScore = 0;
            LockType matched = null;
            for (EjbJarDescriptor.ConcurrentMethodXml cm : xmlConcurrentMethods) {
                if (cm.lockType() != null) {
                    int score = cm.method().specificityScore(method);
                    if (score >= bestScore && score > 0) {
                        bestScore = score;
                        matched = cm.lockType();
                    }
                }
            }
            if (matched != null) {
                return matched;
            }
        }
        if (method != null) {
            jakarta.ejb.Lock methodLock = method.getAnnotation(jakarta.ejb.Lock.class);
            if (methodLock != null) {
                return methodLock.value();
            }
            Class<?> declClass = method.getDeclaringClass();
            if (!declClass.isInterface()) {
                jakarta.ejb.Lock declClassLock = declClass.getAnnotation(jakarta.ejb.Lock.class);
                return declClassLock != null ? declClassLock.value() : LockType.WRITE;
            }
        }
        return defaultLock;
    }

    public long resolveAccessTimeoutNanos(Method method) {
        if (xmlConcurrentMethods != null && !xmlConcurrentMethods.isEmpty()) {
            int bestScore = 0;
            EjbJarDescriptor.AccessTimeoutXml matched = null;
            for (EjbJarDescriptor.ConcurrentMethodXml cm : xmlConcurrentMethods) {
                if (cm.accessTimeout() != null) {
                    int score = cm.method().specificityScore(method);
                    if (score >= bestScore && score > 0) {
                        bestScore = score;
                        matched = cm.accessTimeout();
                    }
                }
            }
            if (matched != null) {
                return toNanos(matched.timeout(), matched.unit());
            }
        }
        if (method != null) {
            jakarta.ejb.AccessTimeout methodTimeout = method.getAnnotation(jakarta.ejb.AccessTimeout.class);
            if (methodTimeout != null) {
                return toNanos(methodTimeout.value(), methodTimeout.unit());
            }
            Class<?> declClass = method.getDeclaringClass();
            if (!declClass.isInterface() && declClass != beanClass) {
                jakarta.ejb.AccessTimeout declClassTimeout = declClass.getAnnotation(jakarta.ejb.AccessTimeout.class);
                if (declClassTimeout != null) {
                    return toNanos(declClassTimeout.value(), declClassTimeout.unit());
                }
            }
        }
        return toNanos(defaultAccessTimeout, defaultAccessTimeoutUnit);
    }

    public TransactionAttributeType resolveTransactionAttribute(Method method) {
        return resolveTransactionAttribute(method, false);
    }

    public TransactionAttributeType resolveTransactionAttribute(Method method, boolean isTimeout) {
        if (xmlTransactions != null && !xmlTransactions.isEmpty()) {
            int bestScore = 0;
            TransactionAttributeType matched = null;
            for (EjbJarDescriptor.ContainerTransactionXml tx : xmlTransactions) {
                if (tx.methodIntf() != null) {
                    boolean timerIntf = "Timer".equalsIgnoreCase(tx.methodIntf());
                    if (isTimeout != timerIntf) {
                        continue;
                    }
                }
                int score = tx.method().specificityScore(method);
                if (score > 0 && tx.methodIntf() != null) {
                    score += 1;
                }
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
            Class<?> declClass = method.getDeclaringClass();
            if (!declClass.isInterface()) {
                TransactionAttribute declClassTa = declClass.getAnnotation(TransactionAttribute.class);
                return declClassTa != null ? declClassTa.value() : TransactionAttributeType.REQUIRED;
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
            // EJB 4.0 Spec 12.3.2.1: inherited un-overridden method uses its declaring superclass's class-level policy
            Class<?> declaring = method.getDeclaringClass();
            if (declaring != null && declaring != beanClass) {
                if (declaring.isAnnotationPresent(DenyAll.class)) {
                    return SecurityPolicy.DENY_ALL;
                }
                if (declaring.isAnnotationPresent(PermitAll.class)) {
                    return SecurityPolicy.PERMIT_ALL;
                }
                RolesAllowed superRoles = declaring.getAnnotation(RolesAllowed.class);
                if (superRoles != null) {
                    return SecurityPolicy.rolesAllowed(Set.of(superRoles.value()));
                }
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
        if (method != null) {
            if (method.isAnnotationPresent(Asynchronous.class)) {
                return true;
            }
            Class<?> declClass = method.getDeclaringClass();
            if (!declClass.isInterface() && declClass.isAnnotationPresent(Asynchronous.class)) {
                return true;
            }
        } else if (beanClass.isAnnotationPresent(Asynchronous.class)) {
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
        if (resolveApplicationExceptionRollback(throwable.getClass()) != null) {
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
        Boolean rollback = resolveApplicationExceptionRollback(throwable.getClass());
        return Boolean.TRUE.equals(rollback);
    }

    /**
     * Walks the exception class hierarchy from most-specific to least-specific, checking XML
     * {@code <application-exception>} before {@link ApplicationException} at each level.
     * Stops immediately at the first declaration found; if it is on a superclass with
     * {@code inherited=false}, returns {@code null} (not an application exception).
     */
    private Boolean resolveApplicationExceptionRollback(Class<?> exClass) {
        for (Class<?> current = exClass;
             current != null && Throwable.class.isAssignableFrom(current);
             current = current.getSuperclass()) {
            boolean isSelf = (current == exClass);
            if (xmlApplicationExceptions != null) {
                for (EjbJarDescriptor.ApplicationExceptionXml xml : xmlApplicationExceptions) {
                    if (current.getName().equals(xml.exceptionClass())) {
                        return (isSelf || xml.inherited()) ? xml.rollback() : null;
                    }
                }
            }
            ApplicationException ann = current.getDeclaredAnnotation(ApplicationException.class);
            if (ann != null) {
                return (isSelf || ann.inherited()) ? ann.rollback() : null;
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
