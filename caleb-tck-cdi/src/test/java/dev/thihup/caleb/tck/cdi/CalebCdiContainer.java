package dev.thihup.caleb.tck.cdi;

import dev.thihup.caleb.core.cdi.EjbLiteExtension;
import dev.thihup.caleb.core.descriptor.EjbJarDescriptor;
import dev.thihup.caleb.core.descriptor.EjbJarXmlParser;
import dev.thihup.caleb.core.interceptor.EjbAsyncInterceptor;
import dev.thihup.caleb.core.interceptor.EjbConcurrencyInterceptor;
import dev.thihup.caleb.core.interceptor.EjbSecurityInterceptor;
import dev.thihup.caleb.core.interceptor.EjbStatefulInterceptor;
import dev.thihup.caleb.core.interceptor.EjbStatelessPoolInterceptor;
import dev.thihup.caleb.core.interceptor.EjbTransactionInterceptor;
import dev.thihup.caleb.core.interceptor.EjbXmlInterceptor;
import jakarta.enterprise.context.control.RequestContextController;
import jakarta.enterprise.inject.se.SeContainer;
import jakarta.enterprise.inject.se.SeContainerInitializer;
import jakarta.enterprise.inject.spi.BeanManager;
import jakarta.enterprise.inject.spi.Extension;
import org.jboss.arquillian.container.spi.client.container.DeployableContainer;
import org.jboss.arquillian.container.spi.client.container.DeploymentException;
import org.jboss.arquillian.container.spi.client.protocol.ProtocolDescription;
import org.jboss.arquillian.container.spi.client.protocol.metadata.ProtocolMetaData;
import org.jboss.shrinkwrap.api.Archive;
import org.jboss.shrinkwrap.api.ArchivePath;
import org.jboss.shrinkwrap.api.Node;
import org.jboss.shrinkwrap.api.asset.ArchiveAsset;
import org.jboss.shrinkwrap.api.asset.Asset;
import org.jboss.shrinkwrap.api.asset.ClassAsset;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

public class CalebCdiContainer implements DeployableContainer<CalebCdiConfiguration> {

    private static final AtomicReference<SeContainer> ACTIVE_CONTAINER = new AtomicReference<>();
    private static final AtomicReference<RequestContextController> REQUEST_CONTROLLER = new AtomicReference<>();
    private static final AtomicReference<org.jboss.weld.context.bound.BoundSessionContext> SESSION_CONTEXT =
            new AtomicReference<>();
    private static final AtomicReference<Map<String, Object>> SESSION_STORE = new AtomicReference<>();

    static BeanManager activeBeanManager() {
        SeContainer container = ACTIVE_CONTAINER.get();
        return container != null && container.isRunning() ? container.getBeanManager() : null;
    }

    @Override
    public Class<CalebCdiConfiguration> getConfigurationClass() {
        return CalebCdiConfiguration.class;
    }

    @Override
    public ProtocolDescription getDefaultProtocol() {
        return new ProtocolDescription("Local");
    }

    @Override
    public void setup(CalebCdiConfiguration configuration) {
    }

    @Override
    public void start() {
    }

    @Override
    public void stop() {
        cleanup();
    }

    @Override
    public ProtocolMetaData deploy(Archive<?> archive) throws DeploymentException {
        cleanup();
        try {
            ClassLoader cl = Thread.currentThread().getContextClassLoader();
            Set<Class<?>> beanClasses = new LinkedHashSet<>();
            beanClasses.add(EjbAsyncInterceptor.class);
            beanClasses.add(EjbStatelessPoolInterceptor.class);
            beanClasses.add(EjbSecurityInterceptor.class);
            beanClasses.add(EjbConcurrencyInterceptor.class);
            beanClasses.add(EjbTransactionInterceptor.class);
            beanClasses.add(EjbStatefulInterceptor.class);
            beanClasses.add(EjbXmlInterceptor.class);

            List<Extension> extensions = new ArrayList<>();
            Set<Class<?>> alternatives = new LinkedHashSet<>();
            Set<Class<? extends java.lang.annotation.Annotation>> alternativeStereotypes = new LinkedHashSet<>();
            Set<Class<?>> interceptors = new LinkedHashSet<>();
            Set<Class<?>> decorators = new LinkedHashSet<>();
            EjbJarDescriptor xmlDescriptor = collectArchiveContents(
                    archive, cl, beanClasses, extensions, alternatives, alternativeStereotypes, interceptors, decorators);
            extensions.add(0, new EjbLiteExtension(xmlDescriptor));

            SeContainerInitializer initializer = SeContainerInitializer.newInstance()
                    .disableDiscovery()
                    .addProperty("org.jboss.weld.proxy.ignoreFinalMethods", ".*")
                    .addExtensions(extensions.toArray(Extension[]::new))
                    .addBeanClasses(beanClasses.toArray(Class<?>[]::new));
            if (!alternatives.isEmpty()) {
                initializer.selectAlternatives(alternatives.toArray(Class<?>[]::new));
            }
            if (!alternativeStereotypes.isEmpty()) {
                @SuppressWarnings("unchecked")
                Class<? extends java.lang.annotation.Annotation>[] stereoArray =
                        alternativeStereotypes.toArray(Class[]::new);
                initializer.selectAlternativeStereotypes(stereoArray);
            }
            if (!interceptors.isEmpty()) {
                initializer.enableInterceptors(interceptors.toArray(Class<?>[]::new));
            }
            if (!decorators.isEmpty()) {
                initializer.enableDecorators(decorators.toArray(Class<?>[]::new));
            }
            SeContainer container = initializer.initialize();

            ACTIVE_CONTAINER.set(container);
            RequestContextController rcc = container.select(RequestContextController.class).get();
            rcc.activate();
            REQUEST_CONTROLLER.set(rcc);
            var sessionCtxInstance = container.select(org.jboss.weld.context.bound.BoundSessionContext.class);
            if (sessionCtxInstance.isResolvable()) {
                org.jboss.weld.context.bound.BoundSessionContext sessionCtx = sessionCtxInstance.get();
                Map<String, Object> store = new java.util.concurrent.ConcurrentHashMap<>();
                sessionCtx.associate(store);
                sessionCtx.activate();
                SESSION_CONTEXT.set(sessionCtx);
                SESSION_STORE.set(store);
            }
            return new ProtocolMetaData();
        } catch (Throwable ex) {
            cleanup();
            throw new DeploymentException("Failed to deploy CDI TCK archive " + archive.getName(), ex);
        }
    }

    @Override
    public void undeploy(Archive<?> archive) {
        cleanup();
    }

    @Override
    public void deploy(org.jboss.shrinkwrap.descriptor.api.Descriptor descriptor) {
    }

    @Override
    public void undeploy(org.jboss.shrinkwrap.descriptor.api.Descriptor descriptor) {
    }

    private static void cleanup() {
        org.jboss.weld.context.bound.BoundSessionContext sessionCtx = SESSION_CONTEXT.getAndSet(null);
        Map<String, Object> store = SESSION_STORE.getAndSet(null);
        if (sessionCtx != null && store != null) {
            try {
                sessionCtx.invalidate();
                sessionCtx.deactivate();
            } catch (RuntimeException ignored) {
                // Best-effort cleanup
            } finally {
                try {
                    sessionCtx.dissociate(store);
                } catch (RuntimeException ignored) {
                    // Best-effort cleanup
                }
            }
        }
        RequestContextController rcc = REQUEST_CONTROLLER.getAndSet(null);
        if (rcc != null) {
            try {
                rcc.deactivate();
            } catch (RuntimeException ignored) {
                // Best-effort cleanup
            }
        }
        SeContainer container = ACTIVE_CONTAINER.getAndSet(null);
        if (container != null && container.isRunning()) {
            try {
                container.close();
            } catch (RuntimeException ignored) {
                // Best-effort cleanup
            }
        }
    }

    private static EjbJarDescriptor collectArchiveContents(
            Archive<?> archive,
            ClassLoader classLoader,
            Set<Class<?>> beanClasses,
            List<Extension> extensions,
            Set<Class<?>> alternatives,
            Set<Class<? extends java.lang.annotation.Annotation>> alternativeStereotypes,
            Set<Class<?>> interceptors,
            Set<Class<?>> decorators) {
        EjbJarDescriptor xmlDescriptor = EjbJarDescriptor.EMPTY;
        for (Map.Entry<ArchivePath, Node> entry : archive.getContent().entrySet()) {
            String path = entry.getKey().get();
            Asset asset = entry.getValue().getAsset();
            if (asset == null) {
                continue;
            }
            if (asset instanceof ArchiveAsset nestedArchive) {
                xmlDescriptor = xmlDescriptor.merge(collectArchiveContents(
                        nestedArchive.getArchive(), classLoader, beanClasses, extensions,
                        alternatives, alternativeStereotypes, interceptors, decorators));
                continue;
            }
            if (path.endsWith("/ejb-jar.xml") || path.equals("ejb-jar.xml")) {
                xmlDescriptor = xmlDescriptor.merge(EjbJarXmlParser.parse(asset.openStream()));
                continue;
            }
            if (path.endsWith("/beans.xml") || path.equals("beans.xml")) {
                parseBeansXml(asset.openStream(), classLoader, alternatives, alternativeStereotypes, interceptors, decorators);
                continue;
            }
            if (path.endsWith("META-INF/services/jakarta.enterprise.inject.spi.Extension")) {
                loadArchiveExtensions(asset, classLoader, extensions);
                continue;
            }
            if (path.endsWith(".class")) {
                Class<?> loaded = loadArchiveClass(path, asset, classLoader);
                if (loaded != null && isRegisterableClass(loaded)) {
                    beanClasses.add(loaded);
                }
            }
        }
        return xmlDescriptor;
    }

    @SuppressWarnings("unchecked")
    private static void parseBeansXml(
            InputStream in,
            ClassLoader cl,
            Set<Class<?>> alternatives,
            Set<Class<? extends java.lang.annotation.Annotation>> alternativeStereotypes,
            Set<Class<?>> interceptors,
            Set<Class<?>> decorators) {
        try (InputStream stream = in) {
            byte[] bytes = stream.readAllBytes();
            if (bytes.length == 0) {
                return;
            }
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            Document doc = factory.newDocumentBuilder().parse(new java.io.ByteArrayInputStream(bytes));
            collectXmlClasses(doc, "alternatives", "class", cl, alternatives);
            collectXmlClasses(doc, "interceptors", "class", cl, interceptors);
            collectXmlClasses(doc, "decorators", "class", cl, decorators);
            Set<Class<?>> stereos = new LinkedHashSet<>();
            collectXmlClasses(doc, "alternatives", "stereotype", cl, stereos);
            for (Class<?> s : stereos) {
                if (s.isAnnotation()) {
                    alternativeStereotypes.add((Class<? extends java.lang.annotation.Annotation>) s);
                }
            }
        } catch (Exception ignored) {
            // Empty or non-XML beans.xml
        }
    }

    private static void collectXmlClasses(
            Document doc, String parentTag, String childTag, ClassLoader cl, Set<Class<?>> out) {
        NodeList parents = doc.getElementsByTagNameNS("*", parentTag);
        for (int i = 0; i < parents.getLength(); i++) {
            if (parents.item(i) instanceof Element parent) {
                NodeList children = parent.getElementsByTagNameNS("*", childTag);
                for (int j = 0; j < children.getLength(); j++) {
                    String name = children.item(j).getTextContent().trim();
                    if (!name.isEmpty()) {
                        try {
                            out.add(Class.forName(name, false, cl));
                        } catch (ClassNotFoundException | LinkageError ignored) {
                            // Ignore unknown class
                        }
                    }
                }
            }
        }
    }

    private static void loadArchiveExtensions(Asset asset, ClassLoader cl, List<Extension> extensions) {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(asset.openStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                int comment = line.indexOf('#');
                String name = (comment >= 0 ? line.substring(0, comment) : line).trim();
                if (name.isEmpty()) {
                    continue;
                }
                Class<?> extClass = Class.forName(name, true, cl);
                if (Extension.class.isAssignableFrom(extClass)) {
                    extensions.add((Extension) extClass.getDeclaredConstructor().newInstance());
                }
            }
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to load CDI Extension from archive service file", ex);
        }
    }

    private static Class<?> loadArchiveClass(String path, Asset asset, ClassLoader cl) {
        if (asset instanceof ClassAsset classAsset) {
            return classAsset.getSource();
        }
        String normalized = path;
        if (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        if (normalized.startsWith("WEB-INF/classes/")) {
            normalized = normalized.substring("WEB-INF/classes/".length());
        }
        String className = normalized.substring(0, normalized.length() - ".class".length()).replace('/', '.');
        try {
            return Class.forName(className, false, cl);
        } catch (ClassNotFoundException | LinkageError ex) {
            return null;
        }
    }

    private static boolean isRegisterableClass(Class<?> cls) {
        if (cls.isInterface() || cls.isAnnotation() || cls.isEnum() || cls.isSynthetic()) {
            return false;
        }
        if (Modifier.isAbstract(cls.getModifiers())
                && !cls.isAnnotationPresent(jakarta.decorator.Decorator.class)) {
            return false;
        }
        if (Throwable.class.isAssignableFrom(cls)) {
            return false;
        }
        return !cls.getName().endsWith("Test");
    }
}
