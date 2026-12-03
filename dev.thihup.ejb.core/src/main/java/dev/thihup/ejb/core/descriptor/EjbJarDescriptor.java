package dev.thihup.ejb.core.descriptor;

import jakarta.ejb.ConcurrencyManagementType;
import jakarta.ejb.TransactionAttributeType;
import jakarta.ejb.TransactionManagementType;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Parsed immutable representation of one or more {@code ejb-jar.xml} and {@code web.xml} deployment descriptors.
 */
public record EjbJarDescriptor(
        List<SessionBeanXml> sessionBeans,
        List<ContainerTransactionXml> containerTransactions,
        List<MethodPermissionXml> methodPermissions,
        List<ExcludeListMethodXml> excludeList,
        List<ApplicationExceptionXml> applicationExceptions,
        List<InterceptorBindingXml> interceptorBindings,
        List<EnvEntryXml> webEnvEntries,
        List<EjbLocalRefXml> webEjbLocalRefs
) {

    public static final EjbJarDescriptor EMPTY = new EjbJarDescriptor(
            List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of()
    );

    public EjbJarDescriptor(
            List<SessionBeanXml> sessionBeans,
            List<ContainerTransactionXml> containerTransactions,
            List<MethodPermissionXml> methodPermissions,
            List<ExcludeListMethodXml> excludeList,
            List<ApplicationExceptionXml> applicationExceptions,
            List<InterceptorBindingXml> interceptorBindings) {
        this(sessionBeans, containerTransactions, methodPermissions, excludeList,
                applicationExceptions, interceptorBindings, List.of(), List.of());
    }

    public EjbJarDescriptor {
        sessionBeans = List.copyOf(sessionBeans);
        containerTransactions = List.copyOf(containerTransactions);
        methodPermissions = List.copyOf(methodPermissions);
        excludeList = List.copyOf(excludeList);
        applicationExceptions = List.copyOf(applicationExceptions);
        interceptorBindings = List.copyOf(interceptorBindings);
        webEnvEntries = webEnvEntries == null ? List.of() : List.copyOf(webEnvEntries);
        webEjbLocalRefs = webEjbLocalRefs == null ? List.of() : List.copyOf(webEjbLocalRefs);
    }

    public record MethodSelector(
            String methodName,
            List<String> methodParams
    ) {
        public MethodSelector {
            methodName = Objects.requireNonNullElse(methodName, "*");
            methodParams = methodParams == null ? null : List.copyOf(methodParams);
        }

        public static MethodSelector wildcard() {
            return new MethodSelector("*", null);
        }

        public static MethodSelector byName(String methodName) {
            return new MethodSelector(methodName, null);
        }

        public static MethodSelector exact(String methodName, List<String> paramTypes) {
            return new MethodSelector(methodName, paramTypes == null ? List.of() : paramTypes);
        }

        /**
         * Returns a match specificity score: 0 (no match), 1 (wildcard {@code *}),
         * 2 (exact method name, any overload), or 3 (exact method name and exact parameter types).
         */
        public int specificityScore(Method method) {
            if (method == null) {
                return "*".equals(methodName) ? 1 : 0;
            }
            if ("*".equals(methodName)) {
                return 1;
            }
            if (!methodName.equals(method.getName())) {
                return 0;
            }
            if (methodParams == null) {
                return 2;
            }
            Class<?>[] actual = method.getParameterTypes();
            if (actual.length != methodParams.size()) {
                return 0;
            }
            for (int i = 0; i < actual.length; i++) {
                if (!actual[i].getName().equals(methodParams.get(i))) {
                    return 0;
                }
            }
            return 3;
        }

        public boolean matches(Method method) {
            return specificityScore(method) > 0;
        }
    }

    public record EnvEntryXml(
            String name,
            String type,
            String value,
            String injectionTargetClass,
            String injectionTargetName
    ) {
    }

    public record EjbLocalRefXml(
            String name,
            String localInterface,
            String ejbLink,
            String lookupName,
            String injectionTargetClass,
            String injectionTargetName
    ) {
    }

    public record SessionBeanXml(
            String ejbName,
            String ejbClass,
            String sessionType,
            TransactionManagementType transactionManagement,
            String runAsRole,
            List<String> businessLocal,
            boolean localBean,
            Boolean startup,
            List<String> dependsOn,
            ConcurrencyManagementType concurrencyManagement,
            List<MethodSelector> asyncMethods,
            List<EnvEntryXml> envEntries,
            List<EjbLocalRefXml> ejbLocalRefs
    ) {
        public SessionBeanXml(
                String ejbName,
                String ejbClass,
                String sessionType,
                TransactionManagementType transactionManagement,
                String runAsRole) {
            this(ejbName, ejbClass, sessionType, transactionManagement, runAsRole,
                    List.of(), false, null, List.of(), null, List.of(), List.of(), List.of());
        }

        public SessionBeanXml {
            businessLocal = businessLocal == null ? List.of() : List.copyOf(businessLocal);
            dependsOn = dependsOn == null ? List.of() : List.copyOf(dependsOn);
            asyncMethods = asyncMethods == null ? List.of() : List.copyOf(asyncMethods);
            envEntries = envEntries == null ? List.of() : List.copyOf(envEntries);
            ejbLocalRefs = ejbLocalRefs == null ? List.of() : List.copyOf(ejbLocalRefs);
        }
    }

    public record ContainerTransactionXml(
            String ejbName,
            MethodSelector method,
            TransactionAttributeType attribute
    ) {
    }

    public record MethodPermissionXml(
            String ejbName,
            MethodSelector method,
            boolean unchecked,
            Set<String> roles
    ) {
        public MethodPermissionXml {
            roles = roles == null ? Set.of() : Set.copyOf(roles);
        }
    }

    public record ExcludeListMethodXml(
            String ejbName,
            MethodSelector method
    ) {
    }

    public record ApplicationExceptionXml(
            String exceptionClass,
            boolean rollback,
            boolean inherited
    ) {
    }

    public record InterceptorBindingXml(
            String ejbName,
            List<String> interceptorClasses,
            MethodSelector method,
            boolean excludeDefaultInterceptors,
            boolean excludeClassInterceptors
    ) {
        public InterceptorBindingXml {
            interceptorClasses = interceptorClasses == null ? List.of() : List.copyOf(interceptorClasses);
        }

        public boolean isDefaultScope() {
            return "*".equals(ejbName) && method == null;
        }

        public boolean isClassScopeFor(String targetEjbName) {
            return targetEjbName.equals(ejbName) && method == null;
        }

        public boolean isMethodScopeFor(String targetEjbName, Method targetMethod) {
            return targetEjbName.equals(ejbName) && method != null && method.matches(targetMethod);
        }
    }

    public EjbJarDescriptor merge(EjbJarDescriptor other) {
        if (other == null) {
            return this;
        }
        List<SessionBeanXml> mergedSessions = new ArrayList<>(sessionBeans.size() + other.sessionBeans.size());
        mergedSessions.addAll(sessionBeans);
        mergedSessions.addAll(other.sessionBeans);

        List<ContainerTransactionXml> mergedTx = new ArrayList<>(containerTransactions.size() + other.containerTransactions.size());
        mergedTx.addAll(containerTransactions);
        mergedTx.addAll(other.containerTransactions);

        List<MethodPermissionXml> mergedPerms = new ArrayList<>(methodPermissions.size() + other.methodPermissions.size());
        mergedPerms.addAll(methodPermissions);
        mergedPerms.addAll(other.methodPermissions);

        List<ExcludeListMethodXml> mergedExcludes = new ArrayList<>(excludeList.size() + other.excludeList.size());
        mergedExcludes.addAll(excludeList);
        mergedExcludes.addAll(other.excludeList);

        List<ApplicationExceptionXml> mergedAppEx = new ArrayList<>(applicationExceptions.size() + other.applicationExceptions.size());
        mergedAppEx.addAll(applicationExceptions);
        mergedAppEx.addAll(other.applicationExceptions);

        List<InterceptorBindingXml> mergedInterceptors = new ArrayList<>(interceptorBindings.size() + other.interceptorBindings.size());
        mergedInterceptors.addAll(interceptorBindings);
        mergedInterceptors.addAll(other.interceptorBindings);

        List<EnvEntryXml> mergedWebEnv = new ArrayList<>(webEnvEntries.size() + other.webEnvEntries.size());
        mergedWebEnv.addAll(webEnvEntries);
        mergedWebEnv.addAll(other.webEnvEntries);

        List<EjbLocalRefXml> mergedWebRefs = new ArrayList<>(webEjbLocalRefs.size() + other.webEjbLocalRefs.size());
        mergedWebRefs.addAll(webEjbLocalRefs);
        mergedWebRefs.addAll(other.webEjbLocalRefs);

        return new EjbJarDescriptor(
                mergedSessions, mergedTx, mergedPerms, mergedExcludes,
                mergedAppEx, mergedInterceptors, mergedWebEnv, mergedWebRefs
        );
    }

    public Optional<SessionBeanXml> findSessionBean(String ejbName, Class<?> beanClass) {
        String className = beanClass != null ? beanClass.getName() : null;
        for (SessionBeanXml sb : sessionBeans) {
            if (ejbName != null && ejbName.equals(sb.ejbName())) {
                return Optional.of(sb);
            }
            if (className != null && className.equals(sb.ejbClass())) {
                return Optional.of(sb);
            }
        }
        return Optional.empty();
    }

    public Optional<SessionBeanXml> findSessionBeanByClass(Class<?> beanClass) {
        if (beanClass == null) {
            return Optional.empty();
        }
        String className = beanClass.getName();
        for (SessionBeanXml sb : sessionBeans) {
            if (className.equals(sb.ejbClass())) {
                return Optional.of(sb);
            }
        }
        return Optional.empty();
    }

    public List<ContainerTransactionXml> containerTransactionsFor(String ejbName) {
        return containerTransactions.stream()
                .filter(tx -> "*".equals(tx.ejbName()) || ejbName.equals(tx.ejbName()))
                .toList();
    }

    public List<MethodPermissionXml> methodPermissionsFor(String ejbName) {
        return methodPermissions.stream()
                .filter(p -> "*".equals(p.ejbName()) || ejbName.equals(p.ejbName()))
                .toList();
    }

    public List<ExcludeListMethodXml> excludeListFor(String ejbName) {
        return excludeList.stream()
                .filter(e -> "*".equals(e.ejbName()) || ejbName.equals(e.ejbName()))
                .toList();
    }

    public List<InterceptorBindingXml> interceptorBindingsFor(String ejbName) {
        return interceptorBindings.stream()
                .filter(b -> "*".equals(b.ejbName()) || ejbName.equals(b.ejbName()))
                .toList();
    }
}
