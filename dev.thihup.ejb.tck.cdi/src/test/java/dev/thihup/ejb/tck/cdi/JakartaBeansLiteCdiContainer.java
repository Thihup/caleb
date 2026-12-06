package dev.thihup.ejb.tck.cdi;

import dev.thihup.ejb.core.cdi.EjbLiteExtension;
import dev.thihup.ejb.core.descriptor.EjbJarDescriptor;
import dev.thihup.ejb.core.descriptor.EjbJarXmlParser;
import dev.thihup.ejb.core.interceptor.EjbAsyncInterceptor;
import dev.thihup.ejb.core.interceptor.EjbConcurrencyInterceptor;
import dev.thihup.ejb.core.interceptor.EjbSecurityInterceptor;
import dev.thihup.ejb.core.interceptor.EjbStatefulInterceptor;
import dev.thihup.ejb.core.interceptor.EjbTransactionInterceptor;
import dev.thihup.ejb.core.interceptor.EjbXmlInterceptor;
import jakarta.enterprise.context.control.RequestContextController;
import jakarta.enterprise.inject.se.SeContainer;
import jakarta.enterprise.inject.se.SeContainerInitializer;
import jakarta.enterprise.inject.spi.BeanManager;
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

import java.lang.reflect.Modifier;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

public class JakartaBeansLiteCdiContainer implements DeployableContainer<JakartaBeansLiteCdiConfiguration> {

    private static final AtomicReference<SeContainer> ACTIVE_CONTAINER = new AtomicReference<>();
    private static final AtomicReference<RequestContextController> REQUEST_CONTROLLER = new AtomicReference<>();

    static BeanManager activeBeanManager() {
        SeContainer container = ACTIVE_CONTAINER.get();
        return container != null && container.isRunning() ? container.getBeanManager() : null;
    }

    @Override
    public Class<JakartaBeansLiteCdiConfiguration> getConfigurationClass() {
        return JakartaBeansLiteCdiConfiguration.class;
    }

    @Override
    public ProtocolDescription getDefaultProtocol() {
        return new ProtocolDescription("Local");
    }

    @Override
    public void setup(JakartaBeansLiteCdiConfiguration configuration) {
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
            beanClasses.add(EjbSecurityInterceptor.class);
            beanClasses.add(EjbConcurrencyInterceptor.class);
            beanClasses.add(EjbTransactionInterceptor.class);
            beanClasses.add(EjbStatefulInterceptor.class);
            beanClasses.add(EjbXmlInterceptor.class);

            EjbJarDescriptor xmlDescriptor = collectArchiveContents(archive, cl, beanClasses);

            SeContainer container = SeContainerInitializer.newInstance()
                    .disableDiscovery()
                    .addProperty("org.jboss.weld.proxy.ignoreFinalMethods", ".*")
                    .addExtensions(new EjbLiteExtension(xmlDescriptor))
                    .addBeanClasses(beanClasses.toArray(Class<?>[]::new))
                    .initialize();

            ACTIVE_CONTAINER.set(container);
            RequestContextController rcc = container.select(RequestContextController.class).get();
            rcc.activate();
            REQUEST_CONTROLLER.set(rcc);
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
            Set<Class<?>> beanClasses) {
        EjbJarDescriptor xmlDescriptor = EjbJarDescriptor.EMPTY;
        for (Map.Entry<ArchivePath, Node> entry : archive.getContent().entrySet()) {
            String path = entry.getKey().get();
            Asset asset = entry.getValue().getAsset();
            if (asset == null) {
                continue;
            }
            if (asset instanceof ArchiveAsset nestedArchive) {
                xmlDescriptor = xmlDescriptor.merge(collectArchiveContents(
                        nestedArchive.getArchive(), classLoader, beanClasses));
                continue;
            }
            if (path.endsWith("/ejb-jar.xml") || path.equals("ejb-jar.xml")) {
                xmlDescriptor = xmlDescriptor.merge(EjbJarXmlParser.parse(asset.openStream()));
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
        if (Modifier.isAbstract(cls.getModifiers())) {
            return false;
        }
        if (Throwable.class.isAssignableFrom(cls)) {
            return false;
        }
        return !cls.getName().endsWith("Test");
    }
}
