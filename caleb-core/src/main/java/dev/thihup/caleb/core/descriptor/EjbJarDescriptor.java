package dev.thihup.caleb.core.descriptor;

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
        List<EjbLocalRefXml> webEjbLocalRefs,
        List<ResourceRefXml> webResourceRefs,
        List<InterceptorDefXml> interceptors,
        List<DataSourceXml> webDataSources
) {

    public static final EjbJarDescriptor EMPTY = new EjbJarDescriptor(
            List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
            List.of(), List.of(), List.of(), List.of(), List.of()
    );

    public EjbJarDescriptor(
            List<SessionBeanXml> sessionBeans,
            List<ContainerTransactionXml> containerTransactions,
            List<MethodPermissionXml> methodPermissions,
            List<ExcludeListMethodXml> excludeList,
            List<ApplicationExceptionXml> applicationExceptions,
            List<InterceptorBindingXml> interceptorBindings) {
        this(sessionBeans, containerTransactions, methodPermissions, excludeList,
                applicationExceptions, interceptorBindings, List.of(), List.of(), List.of(), List.of(), List.of());
    }

    public EjbJarDescriptor(
            List<SessionBeanXml> sessionBeans,
            List<ContainerTransactionXml> containerTransactions,
            List<MethodPermissionXml> methodPermissions,
            List<ExcludeListMethodXml> excludeList,
            List<ApplicationExceptionXml> applicationExceptions,
            List<InterceptorBindingXml> interceptorBindings,
            List<EnvEntryXml> webEnvEntries,
            List<EjbLocalRefXml> webEjbLocalRefs) {
        this(sessionBeans, containerTransactions, methodPermissions, excludeList,
                applicationExceptions, interceptorBindings, webEnvEntries, webEjbLocalRefs, List.of(), List.of(), List.of());
    }

    public EjbJarDescriptor(
            List<SessionBeanXml> sessionBeans,
            List<ContainerTransactionXml> containerTransactions,
            List<MethodPermissionXml> methodPermissions,
            List<ExcludeListMethodXml> excludeList,
            List<ApplicationExceptionXml> applicationExceptions,
            List<InterceptorBindingXml> interceptorBindings,
            List<EnvEntryXml> webEnvEntries,
            List<EjbLocalRefXml> webEjbLocalRefs,
            List<ResourceRefXml> webResourceRefs) {
        this(sessionBeans, containerTransactions, methodPermissions, excludeList,
                applicationExceptions, interceptorBindings, webEnvEntries, webEjbLocalRefs, webResourceRefs, List.of(), List.of());
    }

    public EjbJarDescriptor(
            List<SessionBeanXml> sessionBeans,
            List<ContainerTransactionXml> containerTransactions,
            List<MethodPermissionXml> methodPermissions,
            List<ExcludeListMethodXml> excludeList,
            List<ApplicationExceptionXml> applicationExceptions,
            List<InterceptorBindingXml> interceptorBindings,
            List<EnvEntryXml> webEnvEntries,
            List<EjbLocalRefXml> webEjbLocalRefs,
            List<ResourceRefXml> webResourceRefs,
            List<InterceptorDefXml> interceptors) {
        this(sessionBeans, containerTransactions, methodPermissions, excludeList,
                applicationExceptions, interceptorBindings, webEnvEntries, webEjbLocalRefs, webResourceRefs, interceptors, List.of());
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
        webResourceRefs = webResourceRefs == null ? List.of() : List.copyOf(webResourceRefs);
        interceptors = interceptors == null ? List.of() : List.copyOf(interceptors);
        webDataSources = webDataSources == null ? List.of() : List.copyOf(webDataSources);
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

    public record InjectionTargetXml(
            String className,
            String memberName
    ) {
    }

    public record EnvEntryXml(
            String name,
            String type,
            String value,
            String lookupName,
            List<InjectionTargetXml> injectionTargets
    ) {
        public EnvEntryXml(
                String name,
                String type,
                String value,
                String injectionTargetClass,
                String injectionTargetName) {
            this(name, type, value, null, injectionTargetClass != null && injectionTargetName != null
                    ? List.of(new InjectionTargetXml(injectionTargetClass, injectionTargetName))
                    : List.of());
        }

        public EnvEntryXml {
            injectionTargets = injectionTargets == null ? List.of() : List.copyOf(injectionTargets);
        }
    }

    public record EjbLocalRefXml(
            String name,
            String localInterface,
            String ejbLink,
            String lookupName,
            List<InjectionTargetXml> injectionTargets
    ) {
        public EjbLocalRefXml(
                String name,
                String localInterface,
                String ejbLink,
                String lookupName,
                String injectionTargetClass,
                String injectionTargetName) {
            this(name, localInterface, ejbLink, lookupName, injectionTargetClass != null && injectionTargetName != null
                    ? List.of(new InjectionTargetXml(injectionTargetClass, injectionTargetName))
                    : List.of());
        }

        public EjbLocalRefXml {
            injectionTargets = injectionTargets == null ? List.of() : List.copyOf(injectionTargets);
        }
    }

    public record ResourceRefXml(
            String refName,
            String refType,
            String lookupName,
            List<InjectionTargetXml> injectionTargets
    ) {
        public ResourceRefXml {
            injectionTargets = injectionTargets == null ? List.of() : List.copyOf(injectionTargets);
        }
    }

    public record InterceptorMethodXml(
            String className,
            String methodName
    ) {
    }

    public record InterceptorDefXml(
            String interceptorClass,
            List<InterceptorMethodXml> aroundInvokeMethods,
            List<InterceptorMethodXml> postConstructMethods,
            List<InterceptorMethodXml> preDestroyMethods
    ) {
        public InterceptorDefXml {
            aroundInvokeMethods = aroundInvokeMethods == null ? List.of() : List.copyOf(aroundInvokeMethods);
            postConstructMethods = postConstructMethods == null ? List.of() : List.copyOf(postConstructMethods);
            preDestroyMethods = preDestroyMethods == null ? List.of() : List.copyOf(preDestroyMethods);
        }
    }

    public record RemoveMethodXml(
            MethodSelector beanMethod,
            boolean retainIfException
    ) {
    }

    public record AccessTimeoutXml(
            long timeout,
            java.util.concurrent.TimeUnit unit
    ) {
    }

    public record ConcurrentMethodXml(
            MethodSelector method,
            jakarta.ejb.LockType lockType,
            AccessTimeoutXml accessTimeout
    ) {
    }

    public record TimerXml(
            String second,
            String minute,
            String hour,
            String dayOfMonth,
            String month,
            String dayOfWeek,
            String year,
            String start,
            String end,
            MethodSelector timeoutMethod,
            boolean persistent,
            String timezone,
            String info
    ) {
        public TimerXml {
            second = second != null ? second : "0";
            minute = minute != null ? minute : "0";
            hour = hour != null ? hour : "0";
            dayOfMonth = dayOfMonth != null ? dayOfMonth : "*";
            month = month != null ? month : "*";
            dayOfWeek = dayOfWeek != null ? dayOfWeek : "*";
            year = year != null ? year : "*";
        }
    }

    public record DataSourceXml(
            String name,
            String className,
            String serverName,
            Integer portNumber,
            String databaseName,
            String url,
            String user,
            String password,
            Boolean transactional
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
            List<EjbLocalRefXml> ejbLocalRefs,
            List<ResourceRefXml> resourceRefs,
            List<RemoveMethodXml> removeMethods,
            List<InterceptorMethodXml> aroundInvokeMethods,
            String afterBeginMethod,
            String beforeCompletionMethod,
            String afterCompletionMethod,
            AccessTimeoutXml accessTimeout,
            List<ConcurrentMethodXml> concurrentMethods,
            List<InterceptorMethodXml> postConstructMethods,
            List<InterceptorMethodXml> preDestroyMethods,
            MethodSelector timeoutMethod,
            List<TimerXml> timers,
            List<DataSourceXml> dataSources,
            AccessTimeoutXml statefulTimeout,
            java.util.Map<String, String> securityRoleRefs
    ) {
        public SessionBeanXml(
                String ejbName,
                String ejbClass,
                String sessionType,
                TransactionManagementType transactionManagement,
                String runAsRole) {
            this(ejbName, ejbClass, sessionType, transactionManagement, runAsRole,
                    List.of(), false, null, List.of(), null, List.of(), List.of(), List.of(), List.of(),
                    List.of(), List.of(), null, null, null, null, List.of(), List.of(), List.of(), null, List.of(), List.of(), null, java.util.Map.of());
        }

        public SessionBeanXml(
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
                List<EjbLocalRefXml> ejbLocalRefs) {
            this(ejbName, ejbClass, sessionType, transactionManagement, runAsRole,
                    businessLocal, localBean, startup, dependsOn, concurrencyManagement,
                    asyncMethods, envEntries, ejbLocalRefs, List.of(), List.of(), List.of(),
                    null, null, null, null, List.of(), List.of(), List.of(), null, List.of(), List.of(), null, java.util.Map.of());
        }

        public SessionBeanXml(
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
                List<EjbLocalRefXml> ejbLocalRefs,
                List<ResourceRefXml> resourceRefs) {
            this(ejbName, ejbClass, sessionType, transactionManagement, runAsRole,
                    businessLocal, localBean, startup, dependsOn, concurrencyManagement,
                    asyncMethods, envEntries, ejbLocalRefs, resourceRefs, List.of(), List.of(),
                    null, null, null, null, List.of(), List.of(), List.of(), null, List.of(), List.of(), null, java.util.Map.of());
        }

        public SessionBeanXml {
            businessLocal = businessLocal == null ? List.of() : List.copyOf(businessLocal);
            dependsOn = dependsOn == null ? List.of() : List.copyOf(dependsOn);
            asyncMethods = asyncMethods == null ? List.of() : List.copyOf(asyncMethods);
            envEntries = envEntries == null ? List.of() : List.copyOf(envEntries);
            ejbLocalRefs = ejbLocalRefs == null ? List.of() : List.copyOf(ejbLocalRefs);
            resourceRefs = resourceRefs == null ? List.of() : List.copyOf(resourceRefs);
            removeMethods = removeMethods == null ? List.of() : List.copyOf(removeMethods);
            aroundInvokeMethods = aroundInvokeMethods == null ? List.of() : List.copyOf(aroundInvokeMethods);
            concurrentMethods = concurrentMethods == null ? List.of() : List.copyOf(concurrentMethods);
            postConstructMethods = postConstructMethods == null ? List.of() : List.copyOf(postConstructMethods);
            preDestroyMethods = preDestroyMethods == null ? List.of() : List.copyOf(preDestroyMethods);
            timers = timers == null ? List.of() : List.copyOf(timers);
            dataSources = dataSources == null ? List.of() : List.copyOf(dataSources);
            securityRoleRefs = securityRoleRefs == null ? java.util.Map.of() : java.util.Map.copyOf(securityRoleRefs);
        }
    }

    public record ContainerTransactionXml(
            String ejbName,
            MethodSelector method,
            TransactionAttributeType attribute,
            String methodIntf
    ) {
        public ContainerTransactionXml(
                String ejbName,
                MethodSelector method,
                TransactionAttributeType attribute) {
            this(ejbName, method, attribute, null);
        }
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
            boolean excludeClassInterceptors,
            boolean totalOrder
    ) {
        public InterceptorBindingXml(
                String ejbName,
                List<String> interceptorClasses,
                MethodSelector method,
                boolean excludeDefaultInterceptors,
                boolean excludeClassInterceptors) {
            this(ejbName, interceptorClasses, method, excludeDefaultInterceptors, excludeClassInterceptors, false);
        }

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

        List<ResourceRefXml> mergedWebResRefs = new ArrayList<>(webResourceRefs.size() + other.webResourceRefs.size());
        mergedWebResRefs.addAll(webResourceRefs);
        mergedWebResRefs.addAll(other.webResourceRefs);

        List<InterceptorDefXml> mergedInterceptorDefs = new ArrayList<>(interceptors.size() + other.interceptors.size());
        mergedInterceptorDefs.addAll(interceptors);
        mergedInterceptorDefs.addAll(other.interceptors);

        List<DataSourceXml> mergedWebDataSources = new ArrayList<>(webDataSources.size() + other.webDataSources.size());
        mergedWebDataSources.addAll(webDataSources);
        mergedWebDataSources.addAll(other.webDataSources);

        return new EjbJarDescriptor(
                mergedSessions, mergedTx, mergedPerms, mergedExcludes,
                mergedAppEx, mergedInterceptors, mergedWebEnv, mergedWebRefs, mergedWebResRefs,
                mergedInterceptorDefs, mergedWebDataSources
        );
    }

    public boolean hasInjectionTargetClass(Class<?> candidate) {
        if (candidate == null) {
            return false;
        }
        Set<String> hierarchy = new java.util.HashSet<>();
        for (Class<?> c = candidate; c != null && c != Object.class; c = c.getSuperclass()) {
            hierarchy.add(c.getName());
        }
        if (matchesTarget(webEnvEntries, webEjbLocalRefs, webResourceRefs, hierarchy)) {
            return true;
        }
        for (SessionBeanXml sb : sessionBeans) {
            if (matchesTarget(sb.envEntries(), sb.ejbLocalRefs(), sb.resourceRefs(), hierarchy)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesTarget(List<EnvEntryXml> envs,
                                         List<EjbLocalRefXml> ejbs,
                                         List<ResourceRefXml> resources,
                                         Set<String> hierarchy) {
        for (EnvEntryXml e : envs) {
            for (InjectionTargetXml it : e.injectionTargets()) {
                if (hierarchy.contains(it.className())) {
                    return true;
                }
            }
        }
        for (EjbLocalRefXml r : ejbs) {
            for (InjectionTargetXml it : r.injectionTargets()) {
                if (hierarchy.contains(it.className())) {
                    return true;
                }
            }
        }
        for (ResourceRefXml r : resources) {
            for (InjectionTargetXml it : r.injectionTargets()) {
                if (hierarchy.contains(it.className())) {
                    return true;
                }
            }
        }
        return false;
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

    public List<SessionBeanXml> findAllSessionBeansByClass(Class<?> beanClass) {
        if (beanClass == null) {
            return List.of();
        }
        String className = beanClass.getName();
        List<SessionBeanXml> matches = new ArrayList<>();
        for (SessionBeanXml sb : sessionBeans) {
            if (className.equals(sb.ejbClass())) {
                matches.add(sb);
            }
        }
        return matches;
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
