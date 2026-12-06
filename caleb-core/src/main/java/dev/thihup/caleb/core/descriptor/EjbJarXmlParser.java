package dev.thihup.caleb.core.descriptor;

import jakarta.ejb.ConcurrencyManagementType;
import jakarta.ejb.EJBException;
import jakarta.ejb.TransactionAttributeType;
import jakarta.ejb.TransactionManagementType;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Parses Jakarta Enterprise Beans {@code ejb-jar.xml} and {@code web.xml} descriptors into {@link EjbJarDescriptor}.
 */
public final class EjbJarXmlParser {

    private EjbJarXmlParser() {
    }

    public static EjbJarDescriptor parse(List<InputStream> streams) {
        EjbJarDescriptor combined = EjbJarDescriptor.EMPTY;
        if (streams == null) {
            return combined;
        }
        for (InputStream stream : streams) {
            if (stream != null) {
                combined = combined.merge(parse(stream));
            }
        }
        return combined;
    }

    public static EjbJarDescriptor parse(InputStream stream) {
        if (stream == null) {
            return EjbJarDescriptor.EMPTY;
        }
        Element root = parseRootElement(stream, "ejb-jar.xml");
        if (root == null) {
            return EjbJarDescriptor.EMPTY;
        }

        List<EjbJarDescriptor.SessionBeanXml> sessions = new ArrayList<>();
        List<EjbJarDescriptor.ContainerTransactionXml> transactions = new ArrayList<>();
        List<EjbJarDescriptor.MethodPermissionXml> permissions = new ArrayList<>();
        List<EjbJarDescriptor.ExcludeListMethodXml> excludes = new ArrayList<>();
        List<EjbJarDescriptor.ApplicationExceptionXml> appExceptions = new ArrayList<>();
        List<EjbJarDescriptor.InterceptorBindingXml> interceptorBindings = new ArrayList<>();
        List<EjbJarDescriptor.InterceptorDefXml> interceptorDefs = new ArrayList<>();

        for (Element enterpriseBeans : childElements(root, "enterprise-beans")) {
            for (Element sessionEl : childElements(enterpriseBeans, "session")) {
                sessions.add(parseSessionBean(sessionEl));
            }
        }

        for (Element interceptorsEl : childElements(root, "interceptors")) {
            for (Element interceptorEl : childElements(interceptorsEl, "interceptor")) {
                String cls = childText(interceptorEl, "interceptor-class");
                if (cls != null) {
                    interceptorDefs.add(new EjbJarDescriptor.InterceptorDefXml(
                            cls,
                            parseInterceptorMethods(interceptorEl, "around-invoke"),
                            parseInterceptorMethods(interceptorEl, "post-construct"),
                            parseInterceptorMethods(interceptorEl, "pre-destroy")
                    ));
                }
            }
        }

        for (Element assembly : childElements(root, "assembly-descriptor")) {
            for (Element txEl : childElements(assembly, "container-transaction")) {
                parseContainerTransaction(txEl, transactions);
            }
            for (Element permEl : childElements(assembly, "method-permission")) {
                parseMethodPermission(permEl, permissions);
            }
            for (Element excludeEl : childElements(assembly, "exclude-list")) {
                parseExcludeList(excludeEl, excludes);
            }
            for (Element appExEl : childElements(assembly, "application-exception")) {
                appExceptions.add(parseApplicationException(appExEl));
            }
            for (Element bindingEl : childElements(assembly, "interceptor-binding")) {
                interceptorBindings.add(parseInterceptorBinding(bindingEl));
            }
        }

        return new EjbJarDescriptor(
                sessions, transactions, permissions, excludes, appExceptions, interceptorBindings,
                List.of(), List.of(), List.of(), interceptorDefs
        );
    }

    public static EjbJarDescriptor parseWebXml(InputStream stream) {
        if (stream == null) {
            return EjbJarDescriptor.EMPTY;
        }
        Element root = parseRootElement(stream, "web.xml");
        if (root == null) {
            return EjbJarDescriptor.EMPTY;
        }
        List<EjbJarDescriptor.EnvEntryXml> envEntries = parseEnvEntries(root);
        List<EjbJarDescriptor.EjbLocalRefXml> ejbLocalRefs = parseEjbRefs(root);
        List<EjbJarDescriptor.ResourceRefXml> resourceRefs = parseResourceRefs(root);
        List<EjbJarDescriptor.DataSourceXml> dataSources = parseDataSources(root);
        return new EjbJarDescriptor(
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                envEntries, ejbLocalRefs, resourceRefs, List.of(), dataSources
        );
    }

    private static Element parseRootElement(InputStream stream, String label) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);

            DocumentBuilder builder = factory.newDocumentBuilder();
            Document document;
            try {
                document = builder.parse(stream);
            } finally {
                stream.close();
            }
            return document.getDocumentElement();
        } catch (EJBException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new EJBException("Failed to parse " + label + " deployment descriptor", ex);
        }
    }

    private static EjbJarDescriptor.SessionBeanXml parseSessionBean(Element sessionEl) {
        String ejbName = childText(sessionEl, "ejb-name");
        String ejbClass = childText(sessionEl, "ejb-class");
        String sessionType = childText(sessionEl, "session-type");

        TransactionManagementType tmType = null;
        String txTypeRaw = childText(sessionEl, "transaction-type");
        if (txTypeRaw != null) {
            tmType = switch (txTypeRaw.toLowerCase(Locale.ROOT)) {
                case "bean" -> TransactionManagementType.BEAN;
                case "container" -> TransactionManagementType.CONTAINER;
                default -> throw new EJBException("Unsupported <transaction-type> in ejb-jar.xml: " + txTypeRaw);
            };
        }

        ConcurrencyManagementType cmType = null;
        String cmTypeRaw = childText(sessionEl, "concurrency-management-type");
        if (cmTypeRaw != null) {
            cmType = switch (cmTypeRaw.toLowerCase(Locale.ROOT)) {
                case "bean" -> ConcurrencyManagementType.BEAN;
                case "container" -> ConcurrencyManagementType.CONTAINER;
                default -> throw new EJBException("Unsupported <concurrency-management-type> in ejb-jar.xml: " + cmTypeRaw);
            };
        }

        String runAsRole = null;
        for (Element secId : childElements(sessionEl, "security-identity")) {
            for (Element runAs : childElements(secId, "run-as")) {
                runAsRole = childText(runAs, "role-name");
            }
        }

        java.util.Map<String, String> securityRoleRefs = new java.util.LinkedHashMap<>();
        for (Element roleRefEl : childElements(sessionEl, "security-role-ref")) {
            String roleName = childText(roleRefEl, "role-name");
            String roleLink = childText(roleRefEl, "role-link");
            if (roleName != null && !roleName.isBlank()) {
                securityRoleRefs.put(roleName, (roleLink != null && !roleLink.isBlank()) ? roleLink : roleName);
            }
        }

        List<String> businessLocal = new ArrayList<>();
        for (Element blEl : childElements(sessionEl, "business-local")) {
            String iface = trimmedText(blEl);
            if (!iface.isEmpty()) {
                businessLocal.add(iface);
            }
        }
        String localLegacy = childText(sessionEl, "local");
        if (localLegacy != null && !businessLocal.contains(localLegacy)) {
            businessLocal.add(localLegacy);
        }

        boolean localBean = !childElements(sessionEl, "local-bean").isEmpty();

        String startupRaw = childText(sessionEl, "init-on-startup");
        Boolean startup = startupRaw != null ? Boolean.valueOf(startupRaw) : null;

        List<String> dependsOn = new ArrayList<>();
        for (Element depContainer : childElements(sessionEl, "depends-on")) {
            for (Element depNameEl : childElements(depContainer, "ejb-name")) {
                String depName = trimmedText(depNameEl);
                if (!depName.isEmpty()) {
                    dependsOn.add(depName);
                }
            }
        }

        List<EjbJarDescriptor.MethodSelector> asyncMethods = new ArrayList<>();
        for (Element asyncEl : childElements(sessionEl, "async-method")) {
            asyncMethods.add(parseMethodSelector(asyncEl));
        }

        List<EjbJarDescriptor.EnvEntryXml> envEntries = parseEnvEntries(sessionEl);
        List<EjbJarDescriptor.EjbLocalRefXml> ejbLocalRefs = parseEjbRefs(sessionEl);
        List<EjbJarDescriptor.ResourceRefXml> resourceRefs = parseResourceRefs(sessionEl);

        List<EjbJarDescriptor.RemoveMethodXml> removeMethods = new ArrayList<>();
        for (Element rmEl : childElements(sessionEl, "remove-method")) {
            List<Element> beanMethods = childElements(rmEl, "bean-method");
            if (!beanMethods.isEmpty()) {
                EjbJarDescriptor.MethodSelector selector = parseMethodSelector(beanMethods.get(0));
                String retainRaw = childText(rmEl, "retain-if-exception");
                boolean retain = retainRaw != null && Boolean.parseBoolean(retainRaw);
                removeMethods.add(new EjbJarDescriptor.RemoveMethodXml(selector, retain));
            }
        }

        List<EjbJarDescriptor.InterceptorMethodXml> aroundInvokeMethods =
                parseInterceptorMethods(sessionEl, "around-invoke");
        String afterBeginMethod = parseNamedMethodName(sessionEl, "after-begin-method");
        String beforeCompletionMethod = parseNamedMethodName(sessionEl, "before-completion-method");
        String afterCompletionMethod = parseNamedMethodName(sessionEl, "after-completion-method");

        EjbJarDescriptor.AccessTimeoutXml accessTimeout = null;
        List<Element> atEls = childElements(sessionEl, "access-timeout");
        if (!atEls.isEmpty()) {
            accessTimeout = parseAccessTimeout(atEls.get(0));
        }

        EjbJarDescriptor.AccessTimeoutXml statefulTimeout = null;
        List<Element> stEls = childElements(sessionEl, "stateful-timeout");
        if (!stEls.isEmpty()) {
            statefulTimeout = parseTimeout(stEls.get(0), java.util.concurrent.TimeUnit.MINUTES);
        }

        List<EjbJarDescriptor.ConcurrentMethodXml> concurrentMethods = new ArrayList<>();
        for (Element cmEl : childElements(sessionEl, "concurrent-method")) {
            List<Element> methods = childElements(cmEl, "method");
            if (methods.isEmpty()) {
                continue;
            }
            EjbJarDescriptor.MethodSelector selector = parseMethodSelector(methods.get(0));
            String lockRaw = childText(cmEl, "lock");
            jakarta.ejb.LockType lockType = null;
            if (lockRaw != null) {
                lockType = "read".equalsIgnoreCase(lockRaw) ? jakarta.ejb.LockType.READ : jakarta.ejb.LockType.WRITE;
            }
            EjbJarDescriptor.AccessTimeoutXml methodAt = null;
            List<Element> cmAtEls = childElements(cmEl, "access-timeout");
            if (!cmAtEls.isEmpty()) {
                methodAt = parseAccessTimeout(cmAtEls.get(0));
            }
            concurrentMethods.add(new EjbJarDescriptor.ConcurrentMethodXml(selector, lockType, methodAt));
        }

        List<EjbJarDescriptor.InterceptorMethodXml> postConstructMethods =
                parseInterceptorMethods(sessionEl, "post-construct");
        List<EjbJarDescriptor.InterceptorMethodXml> preDestroyMethods =
                parseInterceptorMethods(sessionEl, "pre-destroy");

        EjbJarDescriptor.MethodSelector timeoutMethod = null;
        List<Element> timeoutMethodEls = childElements(sessionEl, "timeout-method");
        if (!timeoutMethodEls.isEmpty()) {
            timeoutMethod = parseMethodSelector(timeoutMethodEls.get(0));
        }

        List<EjbJarDescriptor.TimerXml> timers = new ArrayList<>();
        for (Element timerEl : childElements(sessionEl, "timer")) {
            timers.add(parseTimer(timerEl));
        }

        List<EjbJarDescriptor.DataSourceXml> dataSources = parseDataSources(sessionEl);

        return new EjbJarDescriptor.SessionBeanXml(
                ejbName,
                ejbClass,
                sessionType,
                tmType,
                runAsRole,
                businessLocal,
                localBean,
                startup,
                dependsOn,
                cmType,
                asyncMethods,
                envEntries,
                ejbLocalRefs,
                resourceRefs,
                removeMethods,
                aroundInvokeMethods,
                afterBeginMethod,
                beforeCompletionMethod,
                afterCompletionMethod,
                accessTimeout,
                concurrentMethods,
                postConstructMethods,
                preDestroyMethods,
                timeoutMethod,
                timers,
                dataSources,
                statefulTimeout,
                securityRoleRefs
        );
    }

    private static List<EjbJarDescriptor.DataSourceXml> parseDataSources(Element parent) {
        List<EjbJarDescriptor.DataSourceXml> out = new ArrayList<>();
        for (Element el : childElements(parent, "data-source")) {
            String name = childText(el, "name");
            if (name == null) {
                continue;
            }
            String className = childText(el, "class-name");
            String serverName = childText(el, "server-name");
            String portRaw = childText(el, "port-number");
            Integer portNumber = portRaw != null ? Integer.valueOf(portRaw) : null;
            String databaseName = childText(el, "database-name");
            String url = childText(el, "url");
            String user = childText(el, "user");
            String password = childText(el, "password");
            String txRaw = childText(el, "transactional");
            Boolean transactional = txRaw != null ? Boolean.valueOf(txRaw) : null;
            out.add(new EjbJarDescriptor.DataSourceXml(
                    name, className, serverName, portNumber, databaseName, url, user, password, transactional));
        }
        return out;
    }

    private static EjbJarDescriptor.TimerXml parseTimer(Element timerEl) {
        String second = null;
        String minute = null;
        String hour = null;
        String dayOfMonth = null;
        String month = null;
        String dayOfWeek = null;
        String year = null;

        List<Element> scheduleEls = childElements(timerEl, "schedule");
        if (!scheduleEls.isEmpty()) {
            Element scheduleEl = scheduleEls.get(0);
            second = childText(scheduleEl, "second");
            minute = childText(scheduleEl, "minute");
            hour = childText(scheduleEl, "hour");
            dayOfMonth = childText(scheduleEl, "day-of-month");
            month = childText(scheduleEl, "month");
            dayOfWeek = childText(scheduleEl, "day-of-week");
            year = childText(scheduleEl, "year");
        }

        String start = childText(timerEl, "start");
        String end = childText(timerEl, "end");

        EjbJarDescriptor.MethodSelector timeoutMethod = null;
        List<Element> tmEls = childElements(timerEl, "timeout-method");
        if (!tmEls.isEmpty()) {
            timeoutMethod = parseMethodSelector(tmEls.get(0));
        }

        String persistentRaw = childText(timerEl, "persistent");
        boolean persistent = persistentRaw == null || Boolean.parseBoolean(persistentRaw);
        String timezone = childText(timerEl, "timezone");
        String info = childText(timerEl, "info");

        return new EjbJarDescriptor.TimerXml(
                second, minute, hour, dayOfMonth, month, dayOfWeek, year,
                start, end, timeoutMethod, persistent, timezone, info
        );
    }

    private static EjbJarDescriptor.AccessTimeoutXml parseAccessTimeout(Element atEl) {
        return parseTimeout(atEl, java.util.concurrent.TimeUnit.MILLISECONDS);
    }

    private static EjbJarDescriptor.AccessTimeoutXml parseTimeout(Element atEl, java.util.concurrent.TimeUnit defaultUnit) {
        String timeoutRaw = childText(atEl, "timeout");
        if (timeoutRaw == null) {
            return null;
        }
        long timeout = Long.parseLong(timeoutRaw);
        String unitRaw = childText(atEl, "unit");
        java.util.concurrent.TimeUnit unit = defaultUnit;
        if (unitRaw != null) {
            unit = switch (unitRaw.toLowerCase(Locale.ROOT)) {
                case "days" -> java.util.concurrent.TimeUnit.DAYS;
                case "hours" -> java.util.concurrent.TimeUnit.HOURS;
                case "minutes" -> java.util.concurrent.TimeUnit.MINUTES;
                case "seconds" -> java.util.concurrent.TimeUnit.SECONDS;
                case "milliseconds" -> java.util.concurrent.TimeUnit.MILLISECONDS;
                case "microseconds" -> java.util.concurrent.TimeUnit.MICROSECONDS;
                case "nanoseconds" -> java.util.concurrent.TimeUnit.NANOSECONDS;
                default -> defaultUnit;
            };
        }
        return new EjbJarDescriptor.AccessTimeoutXml(timeout, unit);
    }

    private static String parseNamedMethodName(Element parent, String tagName) {
        List<Element> els = childElements(parent, tagName);
        if (els.isEmpty()) {
            return null;
        }
        return childText(els.get(0), "method-name");
    }

    private static List<EjbJarDescriptor.EnvEntryXml> parseEnvEntries(Element parent) {
        List<EjbJarDescriptor.EnvEntryXml> out = new ArrayList<>();
        for (Element el : childElements(parent, "env-entry")) {
            String name = childText(el, "env-entry-name");
            String type = childText(el, "env-entry-type");
            String value = rawChildText(el, "env-entry-value");
            String lookupName = childText(el, "lookup-name");
            List<EjbJarDescriptor.InjectionTargetXml> targets = parseInjectionTargets(el);
            if (name != null || !targets.isEmpty()) {
                out.add(new EjbJarDescriptor.EnvEntryXml(name, type, value, lookupName, targets));
            }
        }
        return out;
    }

    private static List<EjbJarDescriptor.EjbLocalRefXml> parseEjbRefs(Element parent) {
        List<EjbJarDescriptor.EjbLocalRefXml> out = new ArrayList<>();
        for (Element el : childElements(parent, "ejb-local-ref")) {
            String name = childText(el, "ejb-ref-name");
            String local = childText(el, "local");
            String ejbLink = childText(el, "ejb-link");
            String lookupName = childText(el, "lookup-name");
            List<EjbJarDescriptor.InjectionTargetXml> targets = parseInjectionTargets(el);
            if (name != null || !targets.isEmpty()) {
                out.add(new EjbJarDescriptor.EjbLocalRefXml(name, local, ejbLink, lookupName, targets));
            }
        }
        for (Element el : childElements(parent, "ejb-ref")) {
            String name = childText(el, "ejb-ref-name");
            String iface = childText(el, "remote");
            String ejbLink = childText(el, "ejb-link");
            String lookupName = childText(el, "lookup-name");
            List<EjbJarDescriptor.InjectionTargetXml> targets = parseInjectionTargets(el);
            if (name != null || !targets.isEmpty()) {
                out.add(new EjbJarDescriptor.EjbLocalRefXml(name, iface, ejbLink, lookupName, targets));
            }
        }
        return out;
    }

    private static List<EjbJarDescriptor.ResourceRefXml> parseResourceRefs(Element parent) {
        List<EjbJarDescriptor.ResourceRefXml> out = new ArrayList<>();
        for (Element el : childElements(parent, "resource-env-ref")) {
            String name = childText(el, "resource-env-ref-name");
            String type = childText(el, "resource-env-ref-type");
            String lookupName = childText(el, "lookup-name");
            List<EjbJarDescriptor.InjectionTargetXml> targets = parseInjectionTargets(el);
            if (name != null || !targets.isEmpty()) {
                out.add(new EjbJarDescriptor.ResourceRefXml(name, type, lookupName, targets));
            }
        }
        for (Element el : childElements(parent, "resource-ref")) {
            String name = childText(el, "res-ref-name");
            String type = childText(el, "res-type");
            String lookupName = childText(el, "lookup-name");
            List<EjbJarDescriptor.InjectionTargetXml> targets = parseInjectionTargets(el);
            if (name != null || !targets.isEmpty()) {
                out.add(new EjbJarDescriptor.ResourceRefXml(name, type, lookupName, targets));
            }
        }
        return out;
    }

    private static List<EjbJarDescriptor.InjectionTargetXml> parseInjectionTargets(Element parent) {
        List<EjbJarDescriptor.InjectionTargetXml> targets = new ArrayList<>();
        for (Element targetEl : childElements(parent, "injection-target")) {
            String targetClass = childText(targetEl, "injection-target-class");
            String targetName = childText(targetEl, "injection-target-name");
            if (targetClass != null && targetName != null) {
                targets.add(new EjbJarDescriptor.InjectionTargetXml(targetClass, targetName));
            }
        }
        return targets;
    }

    private static void parseContainerTransaction(Element txEl,
                                                  List<EjbJarDescriptor.ContainerTransactionXml> out) {
        TransactionAttributeType attr = parseTransAttribute(childText(txEl, "trans-attribute"));
        for (Element methodEl : childElements(txEl, "method")) {
            String ejbName = requiredChildText(methodEl, "ejb-name", "container-transaction/method");
            String methodIntf = childText(methodEl, "method-intf");
            out.add(new EjbJarDescriptor.ContainerTransactionXml(ejbName, parseMethodSelector(methodEl), attr, methodIntf));
        }
    }

    private static void parseMethodPermission(Element permEl,
                                              List<EjbJarDescriptor.MethodPermissionXml> out) {
        boolean unchecked = !childElements(permEl, "unchecked").isEmpty();
        Set<String> roles = new LinkedHashSet<>();
        for (Element roleEl : childElements(permEl, "role-name")) {
            String text = trimmedText(roleEl);
            if (!text.isEmpty()) {
                roles.add(text);
            }
        }
        for (Element methodEl : childElements(permEl, "method")) {
            String ejbName = requiredChildText(methodEl, "ejb-name", "method-permission/method");
            out.add(new EjbJarDescriptor.MethodPermissionXml(ejbName, parseMethodSelector(methodEl), unchecked, roles));
        }
    }

    private static void parseExcludeList(Element excludeEl,
                                         List<EjbJarDescriptor.ExcludeListMethodXml> out) {
        for (Element methodEl : childElements(excludeEl, "method")) {
            String ejbName = requiredChildText(methodEl, "ejb-name", "exclude-list/method");
            out.add(new EjbJarDescriptor.ExcludeListMethodXml(ejbName, parseMethodSelector(methodEl)));
        }
    }

    private static EjbJarDescriptor.ApplicationExceptionXml parseApplicationException(Element appExEl) {
        String exClass = requiredChildText(appExEl, "exception-class", "application-exception");
        String rollbackRaw = childText(appExEl, "rollback");
        boolean rollback = rollbackRaw != null && Boolean.parseBoolean(rollbackRaw);
        String inheritedRaw = childText(appExEl, "inherited");
        boolean inherited = inheritedRaw == null || Boolean.parseBoolean(inheritedRaw);
        return new EjbJarDescriptor.ApplicationExceptionXml(exClass, rollback, inherited);
    }

    private static EjbJarDescriptor.InterceptorBindingXml parseInterceptorBinding(Element bindingEl) {
        String ejbName = requiredChildText(bindingEl, "ejb-name", "interceptor-binding");
        List<String> classes = new ArrayList<>();
        for (Element clsEl : childElements(bindingEl, "interceptor-class")) {
            String cls = trimmedText(clsEl);
            if (!cls.isEmpty()) {
                classes.add(cls);
            }
        }
        boolean totalOrder = false;
        for (Element orderEl : childElements(bindingEl, "interceptor-order")) {
            totalOrder = true;
            for (Element clsEl : childElements(orderEl, "interceptor-class")) {
                String cls = trimmedText(clsEl);
                if (!cls.isEmpty()) {
                    classes.add(cls);
                }
            }
        }
        String excludeDefaultRaw = childText(bindingEl, "exclude-default-interceptors");
        boolean excludeDefault = excludeDefaultRaw != null && Boolean.parseBoolean(excludeDefaultRaw);
        String excludeClassRaw = childText(bindingEl, "exclude-class-interceptors");
        boolean excludeClass = excludeClassRaw != null && Boolean.parseBoolean(excludeClassRaw);

        List<Element> methods = childElements(bindingEl, "method");
        EjbJarDescriptor.MethodSelector selector = methods.isEmpty() ? null : parseMethodSelector(methods.get(0));
        return new EjbJarDescriptor.InterceptorBindingXml(ejbName, classes, selector, excludeDefault, excludeClass, totalOrder);
    }

    private static List<EjbJarDescriptor.InterceptorMethodXml> parseInterceptorMethods(Element parent, String tagName) {
        List<EjbJarDescriptor.InterceptorMethodXml> out = new ArrayList<>();
        for (Element el : childElements(parent, tagName)) {
            String cls = childText(el, "class");
            if (cls == null) {
                cls = childText(el, "lifecycle-callback-class");
            }
            String methodName = childText(el, "method-name");
            if (methodName == null) {
                methodName = childText(el, "lifecycle-callback-method");
            }
            if (methodName != null) {
                out.add(new EjbJarDescriptor.InterceptorMethodXml(cls, methodName));
            }
        }
        return out;
    }

    private static EjbJarDescriptor.MethodSelector parseMethodSelector(Element methodEl) {
        String methodName = childText(methodEl, "method-name");
        if (methodName == null) {
            methodName = "*";
        }
        List<Element> paramsContainer = childElements(methodEl, "method-params");
        if (paramsContainer.isEmpty()) {
            return new EjbJarDescriptor.MethodSelector(methodName, null);
        }
        List<String> paramTypes = new ArrayList<>();
        for (Element paramEl : childElements(paramsContainer.get(0), "method-param")) {
            String paramType = trimmedText(paramEl);
            if (!paramType.isEmpty()) {
                paramTypes.add(paramType);
            }
        }
        return new EjbJarDescriptor.MethodSelector(methodName, paramTypes);
    }

    private static TransactionAttributeType parseTransAttribute(String raw) {
        if (raw == null) {
            throw new EJBException("Missing <trans-attribute> in <container-transaction>");
        }
        return switch (raw.toLowerCase(Locale.ROOT)) {
            case "required" -> TransactionAttributeType.REQUIRED;
            case "requiresnew" -> TransactionAttributeType.REQUIRES_NEW;
            case "mandatory" -> TransactionAttributeType.MANDATORY;
            case "supports" -> TransactionAttributeType.SUPPORTS;
            case "notsupported" -> TransactionAttributeType.NOT_SUPPORTED;
            case "never" -> TransactionAttributeType.NEVER;
            default -> throw new EJBException("Unsupported <trans-attribute> in ejb-jar.xml: " + raw);
        };
    }

    private static List<Element> childElements(Element parent, String localName) {
        List<Element> result = new ArrayList<>();
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node node = children.item(i);
            if (node instanceof Element el) {
                String name = el.getLocalName() != null ? el.getLocalName() : el.getNodeName();
                if (localName.equals(name)) {
                    result.add(el);
                }
            }
        }
        return result;
    }

    private static String childText(Element parent, String localName) {
        List<Element> els = childElements(parent, localName);
        if (els.isEmpty()) {
            return null;
        }
        String text = trimmedText(els.get(0));
        return text.isEmpty() ? null : text;
    }

    private static String rawChildText(Element parent, String localName) {
        List<Element> els = childElements(parent, localName);
        if (els.isEmpty()) {
            return null;
        }
        String content = els.get(0).getTextContent();
        return content != null ? content : "";
    }

    private static String requiredChildText(Element parent, String localName, String context) {
        String text = childText(parent, localName);
        if (text == null) {
            throw new EJBException("Missing <" + localName + "> in <" + context + ">");
        }
        return text;
    }

    private static String trimmedText(Element el) {
        String content = el.getTextContent();
        return content == null ? "" : content.trim();
    }
}
