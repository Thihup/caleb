package dev.thihup.caleb.core.metadata;

import dev.thihup.caleb.core.descriptor.EjbJarDescriptor;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.annotation.security.DeclareRoles;
import jakarta.annotation.security.DenyAll;
import jakarta.annotation.security.PermitAll;
import jakarta.annotation.security.RolesAllowed;
import jakarta.annotation.security.RunAs;
import jakarta.ejb.AccessTimeout;
import jakarta.ejb.AfterBegin;
import jakarta.ejb.AfterCompletion;
import jakarta.ejb.Asynchronous;
import jakarta.ejb.BeforeCompletion;
import jakarta.ejb.ConcurrencyManagement;
import jakarta.ejb.ConcurrencyManagementType;
import jakarta.ejb.DependsOn;
import jakarta.ejb.EJBException;
import jakarta.ejb.Local;
import jakarta.ejb.LocalBean;
import jakarta.ejb.Lock;
import jakarta.ejb.LockType;
import jakarta.ejb.PostActivate;
import jakarta.ejb.PrePassivate;
import jakarta.ejb.Remote;
import jakarta.ejb.Schedule;
import jakarta.ejb.Schedules;
import jakarta.ejb.SessionSynchronization;
import jakarta.ejb.Singleton;
import jakarta.ejb.Startup;
import jakarta.ejb.Stateful;
import jakarta.ejb.StatefulTimeout;
import jakarta.ejb.Stateless;
import jakarta.ejb.TimedObject;
import jakarta.ejb.Timer;
import jakarta.ejb.Timeout;
import jakarta.ejb.TransactionAttribute;
import jakarta.ejb.TransactionAttributeType;
import jakarta.ejb.TransactionManagement;
import jakarta.ejb.TransactionManagementType;

import java.io.Externalizable;
import java.io.Serializable;
import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Extracts Jakarta Enterprise Beans 4.0 Lite metadata from bean classes and validates Lite constraints.
 */
public final class EjbMetadataScanner {

    private EjbMetadataScanner() {
    }

    public static Optional<EjbBeanDescriptor> scan(Class<?> beanClass) {
        return scan(beanClass, EjbJarDescriptor.EMPTY);
    }

    public static Optional<EjbBeanDescriptor> scan(Class<?> beanClass, EjbJarDescriptor xmlDescriptor) {
        return scan(beanClass, xmlDescriptor, null);
    }

    public static Optional<EjbBeanDescriptor> scan(Class<?> beanClass,
                                                   EjbJarDescriptor xmlDescriptor,
                                                   EjbJarDescriptor.SessionBeanXml explicitSessionXml) {
        EjbJarDescriptor effectiveXml = xmlDescriptor != null ? xmlDescriptor : EjbJarDescriptor.EMPTY;
        Stateless stateless = beanClass.getAnnotation(Stateless.class);
        Stateful stateful = beanClass.getAnnotation(Stateful.class);
        Singleton singleton = beanClass.getAnnotation(Singleton.class);

        EjbJarDescriptor.SessionBeanXml xmlByClass = explicitSessionXml != null
                ? explicitSessionXml
                : effectiveXml.findSessionBeanByClass(beanClass).orElse(null);

        int kindCount = (stateless != null ? 1 : 0)
                + (stateful != null ? 1 : 0)
                + (singleton != null ? 1 : 0);
        if (kindCount == 0 && xmlByClass == null) {
            return Optional.empty();
        }
        if (kindCount > 1) {
            throw new EJBException("Bean class " + beanClass.getName()
                    + " must declare only one of @Stateless, @Stateful, or @Singleton");
        }

        validateLiteConstraints(beanClass);

        SessionBeanType type;
        String rawName = null;
        if (stateless != null) {
            type = SessionBeanType.STATELESS;
            rawName = stateless.name();
        } else if (stateful != null) {
            type = SessionBeanType.STATEFUL;
            rawName = stateful.name();
        } else if (singleton != null) {
            type = SessionBeanType.SINGLETON;
            rawName = singleton.name();
        } else if (xmlByClass.sessionType() != null) {
            type = switch (xmlByClass.sessionType().toLowerCase(Locale.ROOT)) {
                case "stateless" -> SessionBeanType.STATELESS;
                case "stateful" -> SessionBeanType.STATEFUL;
                case "singleton" -> SessionBeanType.SINGLETON;
                default -> throw new EJBException("Unsupported <session-type> '" + xmlByClass.sessionType()
                        + "' for class " + beanClass.getName());
            };
        } else {
            return Optional.empty();
        }

        String ejbName = (rawName == null || rawName.isBlank()) ? beanClass.getSimpleName() : rawName;
        EjbJarDescriptor.SessionBeanXml sessionXml = explicitSessionXml != null
                ? explicitSessionXml
                : effectiveXml.findSessionBean(ejbName, beanClass).orElse(xmlByClass);
        if (sessionXml != null && sessionXml.ejbName() != null) {
            ejbName = sessionXml.ejbName();
        }

        boolean startup = findClassAnnotation(beanClass, Startup.class) != null;
        if (sessionXml != null && sessionXml.startup() != null) {
            startup = sessionXml.startup();
        }

        DependsOn dependsOnAnn = findClassAnnotation(beanClass, DependsOn.class);
        List<String> dependsOn = dependsOnAnn != null ? List.of(dependsOnAnn.value()) : List.of();
        if (sessionXml != null && !sessionXml.dependsOn().isEmpty()) {
            dependsOn = sessionXml.dependsOn();
        }

        ConcurrencyManagement cmAnn = findClassAnnotation(beanClass, ConcurrencyManagement.class);
        ConcurrencyManagementType cmType = cmAnn != null ? cmAnn.value() : ConcurrencyManagementType.CONTAINER;
        if (sessionXml != null && sessionXml.concurrencyManagement() != null) {
            cmType = sessionXml.concurrencyManagement();
        }

        Lock lockAnn = findClassAnnotation(beanClass, Lock.class);
        LockType defaultLock = lockAnn != null ? lockAnn.value() : LockType.WRITE;

        AccessTimeout timeoutAnn = findClassAnnotation(beanClass, AccessTimeout.class);
        long timeoutVal = timeoutAnn != null ? timeoutAnn.value() : -1L;
        TimeUnit timeoutUnit = timeoutAnn != null ? timeoutAnn.unit() : TimeUnit.MILLISECONDS;
        if (sessionXml != null && sessionXml.accessTimeout() != null) {
            timeoutVal = sessionXml.accessTimeout().timeout();
            timeoutUnit = sessionXml.accessTimeout().unit();
        }

        TransactionManagement tmAnn = findClassAnnotation(beanClass, TransactionManagement.class);
        TransactionManagementType tmType = tmAnn != null ? tmAnn.value() : TransactionManagementType.CONTAINER;
        if (sessionXml != null && sessionXml.transactionManagement() != null) {
            tmType = sessionXml.transactionManagement();
        }

        TransactionAttribute taAnn = findClassAnnotation(beanClass, TransactionAttribute.class);
        TransactionAttributeType defaultTa = taAnn != null ? taAnn.value() : TransactionAttributeType.REQUIRED;

        List<Class<?>> localInterfaces = new ArrayList<>(discoverLocalInterfaces(beanClass));
        if (sessionXml != null) {
            ClassLoader cl = beanClass.getClassLoader();
            for (String ifaceName : sessionXml.businessLocal()) {
                try {
                    Class<?> iface = Class.forName(ifaceName, false, cl);
                    if (!localInterfaces.contains(iface)) {
                        localInterfaces.add(iface);
                    }
                } catch (ClassNotFoundException ex) {
                    throw new EJBException("Business local interface '" + ifaceName + "' not found for bean " + ejbName, ex);
                }
            }
        }
        boolean noInterfaceView = beanClass.isAnnotationPresent(LocalBean.class)
                || (sessionXml != null && sessionXml.localBean())
                || localInterfaces.isEmpty();

        EjbBeanDescriptor.StatefulMetadata statefulMetadata = null;
        if (type == SessionBeanType.STATEFUL) {
            statefulMetadata = scanStatefulMetadata(beanClass, stateful, tmType, sessionXml);
        }

        EjbBeanDescriptor.TimerMetadata timerMetadata = scanTimerMetadata(beanClass, type, sessionXml);
        EjbBeanDescriptor.SecurityMetadata securityMetadata = scanSecurityMetadata(beanClass, ejbName, sessionXml, effectiveXml);
        List<EjbJarDescriptor.MethodSelector> xmlAsyncMethods =
                sessionXml != null ? sessionXml.asyncMethods() : List.of();
        List<EjbJarDescriptor.ConcurrentMethodXml> xmlConcurrentMethods =
                sessionXml != null ? sessionXml.concurrentMethods() : List.of();

        return Optional.of(new EjbBeanDescriptor(
                beanClass,
                ejbName,
                type,
                startup,
                dependsOn,
                cmType,
                defaultLock,
                timeoutVal,
                timeoutUnit,
                tmType,
                defaultTa,
                List.copyOf(localInterfaces),
                noInterfaceView,
                statefulMetadata,
                timerMetadata,
                securityMetadata,
                effectiveXml.containerTransactionsFor(ejbName),
                effectiveXml.applicationExceptions(),
                xmlAsyncMethods,
                xmlConcurrentMethods
        ));
    }

    private static EjbBeanDescriptor.SecurityMetadata scanSecurityMetadata(
            Class<?> beanClass,
            String ejbName,
            EjbJarDescriptor.SessionBeanXml sessionXml,
            EjbJarDescriptor xmlDescriptor) {
        EjbBeanDescriptor.SecurityPolicy classPolicy = resolveSecurityPolicyAnnotation(beanClass, "class " + beanClass.getName());
        for (Method method : allHierarchyDeclaredMethods(beanClass)) {
            resolveSecurityPolicyAnnotation(method, beanClass.getName() + "." + method.getName());
        }

        Set<String> declaredRoles = new LinkedHashSet<>();
        DeclareRoles declareRolesAnn = beanClass.getAnnotation(DeclareRoles.class);
        if (declareRolesAnn != null) {
            declaredRoles.addAll(List.of(declareRolesAnn.value()));
        }

        String runAsRole = null;
        RunAs runAsAnn = beanClass.getAnnotation(RunAs.class);
        if (runAsAnn != null && !runAsAnn.value().isBlank()) {
            runAsRole = runAsAnn.value().trim();
        }
        if (sessionXml != null && sessionXml.runAsRole() != null) {
            runAsRole = sessionXml.runAsRole();
        }

        return new EjbBeanDescriptor.SecurityMetadata(
                classPolicy != null ? classPolicy : EjbBeanDescriptor.SecurityPolicy.PERMIT_ALL,
                Set.copyOf(declaredRoles),
                runAsRole,
                xmlDescriptor.methodPermissionsFor(ejbName),
                xmlDescriptor.excludeListFor(ejbName),
                sessionXml != null ? sessionXml.securityRoleRefs() : java.util.Map.of()
        );
    }

    private static EjbBeanDescriptor.SecurityPolicy resolveSecurityPolicyAnnotation(AnnotatedElement element, String label) {
        boolean denyAll = element.isAnnotationPresent(DenyAll.class);
        boolean permitAll = element.isAnnotationPresent(PermitAll.class);
        RolesAllowed rolesAllowed = element.getAnnotation(RolesAllowed.class);
        int count = (denyAll ? 1 : 0) + (permitAll ? 1 : 0) + (rolesAllowed != null ? 1 : 0);
        if (count > 1) {
            throw new EJBException("Conflicting security annotations (@DenyAll/@PermitAll/@RolesAllowed) on " + label);
        }
        if (denyAll) {
            return EjbBeanDescriptor.SecurityPolicy.DENY_ALL;
        }
        if (permitAll) {
            return EjbBeanDescriptor.SecurityPolicy.PERMIT_ALL;
        }
        if (rolesAllowed != null) {
            return EjbBeanDescriptor.SecurityPolicy.rolesAllowed(Set.of(rolesAllowed.value()));
        }
        return null;
    }

    private static EjbBeanDescriptor.TimerMetadata scanTimerMetadata(
            Class<?> beanClass,
            SessionBeanType type,
            EjbJarDescriptor.SessionBeanXml sessionXml) {
        List<Method> allMethods = allHierarchyDeclaredMethods(beanClass);
        List<Method> timeoutMethods = findAnnotatedMethods(beanClass, Timeout.class);
        boolean implementsTimedObject = TimedObject.class.isAssignableFrom(beanClass);

        List<EjbBeanDescriptor.ScheduledMethod> scheduledMethods = new ArrayList<>();
        for (Method method : allMethods) {
            Schedules schedulesAnn = method.getAnnotation(Schedules.class);
            Schedule scheduleAnn = method.getAnnotation(Schedule.class);
            if (schedulesAnn != null) {
                validateTimerCallbackMethod(beanClass, method, "@Schedules");
                for (Schedule s : schedulesAnn.value()) {
                    scheduledMethods.add(new EjbBeanDescriptor.ScheduledMethod(method, s));
                }
            } else if (scheduleAnn != null) {
                validateTimerCallbackMethod(beanClass, method, "@Schedule");
                scheduledMethods.add(new EjbBeanDescriptor.ScheduledMethod(method, scheduleAnn));
            }
        }

        Method xmlTimeoutMethod = null;
        if (sessionXml != null) {
            if (sessionXml.timeoutMethod() != null) {
                xmlTimeoutMethod = resolveXmlTimerMethod(beanClass, allMethods, sessionXml.timeoutMethod(), "<timeout-method>");
            }
            for (EjbJarDescriptor.TimerXml timerXml : sessionXml.timers()) {
                if (timerXml.timeoutMethod() == null) {
                    throw new EJBException("XML <timer> on bean " + beanClass.getName() + " is missing <timeout-method>");
                }
                Method callbackMethod = resolveXmlTimerMethod(beanClass, allMethods, timerXml.timeoutMethod(), "<timer>");
                validateTimerCallbackMethod(beanClass, callbackMethod, "<timer>");
                scheduledMethods.add(new EjbBeanDescriptor.ScheduledMethod(callbackMethod, null, timerXml));
            }
        }

        if (type == SessionBeanType.STATEFUL) {
            if (!timeoutMethods.isEmpty() || implementsTimedObject || xmlTimeoutMethod != null || !scheduledMethods.isEmpty()) {
                throw new EJBException("@Stateful bean " + beanClass.getName()
                        + " cannot implement TimedObject or declare @Timeout, @Schedule, @Schedules, or XML timers");
            }
            return new EjbBeanDescriptor.TimerMetadata(null, List.of());
        }

        if (timeoutMethods.size() > 1) {
            throw new EJBException("Bean " + beanClass.getName() + " declares multiple @Timeout methods");
        }

        Method timeoutMethod = null;
        if (implementsTimedObject) {
            try {
                timeoutMethod = beanClass.getMethod("ejbTimeout", Timer.class);
            } catch (NoSuchMethodException e) {
                throw new EJBException("TimedObject " + beanClass.getName() + " missing ejbTimeout(Timer)", e);
            }
        }
        if (!timeoutMethods.isEmpty()) {
            Method annotated = timeoutMethods.get(0);
            validateTimerCallbackMethod(beanClass, annotated, "@Timeout");
            if (timeoutMethod != null && !timeoutMethod.equals(annotated)) {
                throw new EJBException("Bean " + beanClass.getName()
                        + " cannot both implement TimedObject and declare @Timeout on a different method");
            }
            timeoutMethod = annotated;
        }
        if (xmlTimeoutMethod != null) {
            validateTimerCallbackMethod(beanClass, xmlTimeoutMethod, "<timeout-method>");
            timeoutMethod = xmlTimeoutMethod;
        }

        return new EjbBeanDescriptor.TimerMetadata(timeoutMethod, List.copyOf(scheduledMethods));
    }

    private static Method resolveXmlTimerMethod(Class<?> beanClass,
                                                List<Method> allMethods,
                                                EjbJarDescriptor.MethodSelector selector,
                                                String context) {
        Method fallback = null;
        for (int i = allMethods.size() - 1; i >= 0; i--) {
            Method method = allMethods.get(i);
            if (!selector.matches(method)) {
                continue;
            }
            int paramCount = method.getParameterCount();
            boolean validSignature = method.getReturnType() == void.class
                    && (paramCount == 0 || (paramCount == 1 && method.getParameterTypes()[0] == Timer.class));
            if (validSignature) {
                return method;
            }
            if (fallback == null) {
                fallback = method;
            }
        }
        if (fallback != null) {
            return fallback;
        }
        throw new EJBException("XML " + context + " method '" + selector.methodName()
                + "' not found on bean " + beanClass.getName());
    }

    private static void validateTimerCallbackMethod(Class<?> beanClass, Method method, String annotationName) {
        if (Modifier.isStatic(method.getModifiers()) || Modifier.isFinal(method.getModifiers())) {
            throw new EJBException(annotationName + " method " + method.getName() + " on "
                    + beanClass.getName() + " must not be static or final");
        }
        if (method.getReturnType() != void.class) {
            throw new EJBException(annotationName + " method " + method.getName() + " on "
                    + beanClass.getName() + " must return void");
        }
        int paramCount = method.getParameterCount();
        if (paramCount > 1 || (paramCount == 1 && method.getParameterTypes()[0] != Timer.class)) {
            throw new EJBException(annotationName + " method " + method.getName() + " on "
                    + beanClass.getName() + " must take 0 parameters or a single jakarta.ejb.Timer parameter");
        }
    }

    private static List<Method> allHierarchyDeclaredMethods(Class<?> beanClass) {
        List<Class<?>> hierarchy = new ArrayList<>();
        for (Class<?> current = beanClass; current != null && current != Object.class; current = current.getSuperclass()) {
            hierarchy.add(0, current);
        }
        List<Method> methods = new ArrayList<>();
        for (Class<?> current : hierarchy) {
            for (Method method : current.getDeclaredMethods()) {
                if (method.isSynthetic() || method.isBridge()) {
                    continue;
                }
                int overriddenIdx = -1;
                for (int i = 0; i < methods.size(); i++) {
                    if (isOverriddenBy(methods.get(i), method)) {
                        overriddenIdx = i;
                        break;
                    }
                }
                if (overriddenIdx >= 0) {
                    methods.set(overriddenIdx, method);
                } else {
                    methods.add(method);
                }
            }
        }
        return methods;
    }

    private static boolean isOverriddenBy(Method superMethod, Method subMethod) {
        if (Modifier.isPrivate(superMethod.getModifiers()) || Modifier.isStatic(superMethod.getModifiers())) {
            return false;
        }
        if (!superMethod.getName().equals(subMethod.getName())
                || !Arrays.equals(superMethod.getParameterTypes(), subMethod.getParameterTypes())) {
            return false;
        }
        if (Modifier.isPublic(superMethod.getModifiers()) || Modifier.isProtected(superMethod.getModifiers())) {
            return true;
        }
        return superMethod.getDeclaringClass().getPackageName().equals(subMethod.getDeclaringClass().getPackageName());
    }

    private static <A extends Annotation> A findClassAnnotation(Class<?> beanClass, Class<A> annotation) {
        for (Class<?> current = beanClass; current != null && current != Object.class; current = current.getSuperclass()) {
            A ann = current.getAnnotation(annotation);
            if (ann != null) {
                return ann;
            }
        }
        return null;
    }

    private static EjbBeanDescriptor.StatefulMetadata scanStatefulMetadata(
            Class<?> beanClass,
            Stateful statefulAnn,
            TransactionManagementType tmType,
            EjbJarDescriptor.SessionBeanXml sessionXml) {
        StatefulTimeout stTimeout = beanClass.getAnnotation(StatefulTimeout.class);
        long timeoutNanos = -1L;
        if (stTimeout != null) {
            long value = stTimeout.value();
            if (value == 0) {
                timeoutNanos = 0L;
            } else if (value > 0) {
                timeoutNanos = stTimeout.unit().toNanos(value);
            }
        }
        if (sessionXml != null && sessionXml.statefulTimeout() != null) {
            long value = sessionXml.statefulTimeout().timeout();
            if (value < 0) {
                timeoutNanos = -1L;
            } else if (value == 0) {
                timeoutNanos = 0L;
            } else {
                timeoutNanos = sessionXml.statefulTimeout().unit().toNanos(value);
            }
        }

        List<Method> prePassivate = findAnnotatedMethods(beanClass, PrePassivate.class);
        List<Method> postActivate = findAnnotatedMethods(beanClass, PostActivate.class);
        List<Method> preDestroy = findAnnotatedMethods(beanClass, PreDestroy.class);

        boolean implementsSync = SessionSynchronization.class.isAssignableFrom(beanClass);
        Method afterBegin = findSingleSyncMethod(beanClass, AfterBegin.class, 0);
        Method beforeCompletion = findSingleSyncMethod(beanClass, BeforeCompletion.class, 0);
        Method afterCompletion = findSingleSyncMethod(beanClass, AfterCompletion.class, 1);

        if (sessionXml != null) {
            if (afterBegin == null && sessionXml.afterBeginMethod() != null) {
                afterBegin = findMethodByNameAndParamCount(beanClass, sessionXml.afterBeginMethod(), 0);
            }
            if (beforeCompletion == null && sessionXml.beforeCompletionMethod() != null) {
                beforeCompletion = findMethodByNameAndParamCount(beanClass, sessionXml.beforeCompletionMethod(), 0);
            }
            if (afterCompletion == null && sessionXml.afterCompletionMethod() != null) {
                afterCompletion = findMethodByNameAndParamCount(beanClass, sessionXml.afterCompletionMethod(), 1);
            }
        }

        if (afterCompletion != null) {
            Class<?> paramType = afterCompletion.getParameterTypes()[0];
            if (paramType != boolean.class && paramType != Boolean.class) {
                throw new EJBException("@AfterCompletion method " + afterCompletion.getName()
                        + " on " + beanClass.getName() + " must accept a single boolean parameter");
            }
        }

        EjbBeanDescriptor.StatefulMetadata metadata = new EjbBeanDescriptor.StatefulMetadata(
                statefulAnn == null || statefulAnn.passivationCapable(),
                timeoutNanos,
                List.copyOf(prePassivate),
                List.copyOf(postActivate),
                List.copyOf(preDestroy),
                implementsSync,
                afterBegin,
                beforeCompletion,
                afterCompletion,
                sessionXml != null ? sessionXml.removeMethods() : List.of()
        );

        if (tmType == TransactionManagementType.BEAN && metadata.hasSessionSynchronization()) {
            throw new EJBException("Bean-Managed Transaction (BMT) @Stateful bean " + beanClass.getName()
                    + " cannot implement SessionSynchronization or declare @AfterBegin/@BeforeCompletion/@AfterCompletion");
        }

        return metadata;
    }

    private static List<Method> findAnnotatedMethods(Class<?> beanClass, Class<? extends Annotation> annotation) {
        List<Method> found = new ArrayList<>();
        for (Method method : allHierarchyDeclaredMethods(beanClass)) {
            if (method.isAnnotationPresent(annotation)) {
                found.add(method);
            }
        }
        return found;
    }

    private static Method findSingleSyncMethod(Class<?> beanClass,
                                               Class<? extends Annotation> annotation,
                                               int expectedParamCount) {
        List<Method> methods = findAnnotatedMethods(beanClass, annotation);
        if (methods.size() > 1) {
            throw new EJBException("Multiple @" + annotation.getSimpleName()
                    + " methods declared on @Stateful bean " + beanClass.getName());
        }
        if (methods.isEmpty()) {
            return null;
        }
        Method method = methods.get(0);
        if (method.getParameterCount() != expectedParamCount) {
            throw new EJBException("@" + annotation.getSimpleName() + " method " + method.getName()
                    + " on " + beanClass.getName() + " must declare " + expectedParamCount + " parameter(s)");
        }
        return method;
    }

    private static Method findMethodByNameAndParamCount(Class<?> beanClass, String methodName, int expectedParamCount) {
        for (Class<?> current = beanClass; current != null && current != Object.class; current = current.getSuperclass()) {
            for (Method m : current.getDeclaredMethods()) {
                if (!m.isSynthetic() && !m.isBridge()
                        && m.getName().equals(methodName)
                        && m.getParameterCount() == expectedParamCount) {
                    return m;
                }
            }
        }
        return null;
    }

    private static void validateLiteConstraints(Class<?> beanClass) {
        if (beanClass.isAnnotationPresent(Remote.class)) {
            throw new EJBException("@Remote is not supported in Jakarta Enterprise Beans Lite: " + beanClass.getName());
        }
        for (Class<?> iface : beanClass.getInterfaces()) {
            if (iface.isAnnotationPresent(Remote.class)) {
                throw new EJBException("@Remote interface " + iface.getName()
                        + " is not supported in Jakarta Enterprise Beans Lite on bean " + beanClass.getName());
            }
        }
        boolean classAsync = beanClass.isAnnotationPresent(Asynchronous.class);
        for (Method method : beanClass.getMethods()) {
            if (method.getDeclaringClass() == Object.class || Modifier.isStatic(method.getModifiers())) {
                continue;
            }
            if (method.isAnnotationPresent(PostConstruct.class)
                    || method.isAnnotationPresent(PreDestroy.class)
                    || method.isAnnotationPresent(PrePassivate.class)
                    || method.isAnnotationPresent(PostActivate.class)) {
                continue;
            }
            if (classAsync || method.isAnnotationPresent(Asynchronous.class)) {
                Class<?> returnType = method.getReturnType();
                if (returnType != void.class && returnType != Future.class) {
                    throw new EJBException("@Asynchronous method " + beanClass.getName() + "." + method.getName()
                            + " must return void or java.util.concurrent.Future, found " + returnType.getName());
                }
            }
        }
    }

    private static List<Class<?>> discoverLocalInterfaces(Class<?> beanClass) {
        List<Class<?>> result = new ArrayList<>();
        Local beanLocal = beanClass.getAnnotation(Local.class);
        if (beanLocal != null) {
            if (beanLocal.value().length > 0) {
                for (Class<?> localIface : beanLocal.value()) {
                    if (!localIface.isInterface()) {
                        throw new EJBException("@Local target " + localIface.getName()
                                + " on bean " + beanClass.getName() + " must be an interface");
                    }
                    if (!localIface.isAssignableFrom(beanClass) && !implementsAllInterfaceMethods(beanClass, localIface)) {
                        throw new EJBException("Bean " + beanClass.getName()
                                + " does not implement @Local interface " + localIface.getName());
                    }
                    result.add(localIface);
                }
                return result;
            }
            List<Class<?>> candidates = businessInterfaceCandidates(beanClass);
            if (candidates.size() != 1) {
                throw new EJBException("@Local without explicit value on bean " + beanClass.getName()
                        + " requires exactly one implemented business interface, found: " + candidates.size());
            }
            result.add(candidates.get(0));
            return result;
        }

        for (Class<?> iface : beanClass.getInterfaces()) {
            if (isExcludedInterface(iface)) {
                continue;
            }
            if (iface.isAnnotationPresent(Local.class)) {
                result.add(iface);
            }
        }
        if (!result.isEmpty() || beanClass.isAnnotationPresent(LocalBean.class)) {
            return result;
        }

        List<Class<?>> candidates = businessInterfaceCandidates(beanClass);
        if (candidates.size() == 1) {
            result.add(candidates.get(0));
        }
        return result;
    }

    private static List<Class<?>> businessInterfaceCandidates(Class<?> beanClass) {
        List<Class<?>> candidates = new ArrayList<>();
        for (Class<?> iface : beanClass.getInterfaces()) {
            if (!isExcludedInterface(iface)) {
                candidates.add(iface);
            }
        }
        return candidates;
    }

    private static boolean implementsAllInterfaceMethods(Class<?> beanClass, Class<?> iface) {
        for (Method m : iface.getMethods()) {
            if (Modifier.isStatic(m.getModifiers())
                    || m.isDefault()
                    || m.getDeclaringClass() == Object.class) {
                continue;
            }
            try {
                beanClass.getMethod(m.getName(), m.getParameterTypes());
            } catch (NoSuchMethodException ex) {
                return false;
            }
        }
        return true;
    }

    private static boolean isExcludedInterface(Class<?> iface) {
        return iface == Serializable.class
                || iface == Externalizable.class
                || iface.getName().startsWith("jakarta.ejb.");
    }
}
