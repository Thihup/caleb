package dev.thihup.ejb.core.descriptor;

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
 * Parses Jakarta Enterprise Beans {@code ejb-jar.xml} descriptors into {@link EjbJarDescriptor}.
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

            Element root = document.getDocumentElement();
            if (root == null) {
                return EjbJarDescriptor.EMPTY;
            }

            List<EjbJarDescriptor.SessionBeanXml> sessions = new ArrayList<>();
            List<EjbJarDescriptor.ContainerTransactionXml> transactions = new ArrayList<>();
            List<EjbJarDescriptor.MethodPermissionXml> permissions = new ArrayList<>();
            List<EjbJarDescriptor.ExcludeListMethodXml> excludes = new ArrayList<>();
            List<EjbJarDescriptor.ApplicationExceptionXml> appExceptions = new ArrayList<>();
            List<EjbJarDescriptor.InterceptorBindingXml> interceptorBindings = new ArrayList<>();

            for (Element enterpriseBeans : childElements(root, "enterprise-beans")) {
                for (Element sessionEl : childElements(enterpriseBeans, "session")) {
                    sessions.add(parseSessionBean(sessionEl));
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
                    sessions, transactions, permissions, excludes, appExceptions, interceptorBindings
            );
        } catch (EJBException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new EJBException("Failed to parse ejb-jar.xml deployment descriptor", ex);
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

        String runAsRole = null;
        for (Element secId : childElements(sessionEl, "security-identity")) {
            for (Element runAs : childElements(secId, "run-as")) {
                runAsRole = childText(runAs, "role-name");
            }
        }

        return new EjbJarDescriptor.SessionBeanXml(ejbName, ejbClass, sessionType, tmType, runAsRole);
    }

    private static void parseContainerTransaction(Element txEl,
                                                  List<EjbJarDescriptor.ContainerTransactionXml> out) {
        TransactionAttributeType attr = parseTransAttribute(childText(txEl, "trans-attribute"));
        for (Element methodEl : childElements(txEl, "method")) {
            String ejbName = requiredChildText(methodEl, "ejb-name", "container-transaction/method");
            out.add(new EjbJarDescriptor.ContainerTransactionXml(ejbName, parseMethodSelector(methodEl), attr));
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
        for (Element orderEl : childElements(bindingEl, "interceptor-order")) {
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
        return new EjbJarDescriptor.InterceptorBindingXml(ejbName, classes, selector, excludeDefault, excludeClass);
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
