package dev.thihup.caleb.tck.arquillian;

import dev.thihup.caleb.core.cdi.EjbLiteExtension;
import dev.thihup.caleb.core.cdi.EjbRegistry;
import dev.thihup.caleb.core.descriptor.EjbJarDescriptor;
import dev.thihup.caleb.core.descriptor.EjbJarXmlParser;
import dev.thihup.caleb.core.interceptor.EjbAsyncInterceptor;
import dev.thihup.caleb.core.interceptor.EjbConcurrencyInterceptor;
import dev.thihup.caleb.core.interceptor.EjbSecurityInterceptor;
import dev.thihup.caleb.core.interceptor.EjbStatefulInterceptor;
import dev.thihup.caleb.core.interceptor.EjbStatelessPoolInterceptor;
import dev.thihup.caleb.core.interceptor.EjbTransactionInterceptor;
import dev.thihup.caleb.core.interceptor.EjbXmlInterceptor;
import dev.thihup.caleb.spi.NamingProvider;
import dev.thihup.caleb.spi.TransactionProvider;
import jakarta.enterprise.inject.se.SeContainer;
import jakarta.enterprise.inject.se.SeContainerInitializer;
import jakarta.enterprise.inject.spi.BeanManager;
import jakarta.servlet.Filter;
import jakarta.servlet.Servlet;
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
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Embedded Arquillian {@link DeployableContainer} running Jakarta Enterprise Beans 4.0 Lite TCK
 * deployments inside Weld SE + {@code caleb}.
 */
public class CalebContainer implements DeployableContainer<CalebConfiguration> {

    private static final String MODULE_NAME_PROPERTY = "dev.thihup.caleb.moduleName";
    private String previousModuleName;

    public CalebContainer() {
    }

    @Override
    public Class<CalebConfiguration> getConfigurationClass() {
        return CalebConfiguration.class;
    }

    @Override
    public ProtocolDescription getDefaultProtocol() {
        return new ProtocolDescription("javatest");
    }

    @Override
    public ProtocolMetaData deploy(Archive<?> archive) throws DeploymentException {
        try {
            String moduleName = extractModuleName(archive.getName());
            previousModuleName = System.getProperty(MODULE_NAME_PROPERTY);
            System.setProperty(MODULE_NAME_PROPERTY, moduleName);

            ClassLoader classLoader = Thread.currentThread().getContextClassLoader();
            Set<Class<?>> beanClasses = new LinkedHashSet<>();
            Set<Class<?>> allArchiveClasses = new LinkedHashSet<>();
            List<TckPersistenceManager.PersistenceUnitSpec> persistenceUnits = new ArrayList<>();
            addCoreInterceptors(beanClasses);

            EjbJarDescriptor xmlDescriptor = collectArchiveContents(
                    archive, classLoader, beanClasses, allArchiveClasses, persistenceUnits);
            TckPersistenceManager persistenceManager = new TckPersistenceManager(
                    persistenceUnits, allArchiveClasses, xmlDescriptor, classLoader);

            SeContainer container = SeContainerInitializer.newInstance()
                    .disableDiscovery()
                    .addProperty("org.jboss.weld.proxy.ignoreFinalMethods", ".*")
                    .addExtensions(
                            new EjbLiteExtension(xmlDescriptor),
                            new TckPersistenceExtension(persistenceManager, moduleName, classLoader))
                    .addBeanClasses(beanClasses.toArray(Class<?>[]::new))
                    .initialize();

            BeanManager beanManager = container.getBeanManager();
            EjbRegistry registry = container.select(EjbRegistry.class).get();
            NamingProvider namingProvider = container.select(NamingProvider.class).get();
            TransactionProvider transactionProvider = container.select(TransactionProvider.class).get();

            ActiveDeployment.set(new ActiveDeployment(
                    container,
                    beanManager,
                    registry,
                    namingProvider,
                    transactionProvider,
                    moduleName,
                    classLoader,
                    persistenceManager
            ));
            return new ProtocolMetaData();
        } catch (Throwable ex) {
            cleanupDeployment();
            throw new DeploymentException("Failed to deploy TCK archive " + archive.getName(), ex);
        }
    }

    @Override
    public void undeploy(Archive<?> archive) {
        cleanupDeployment();
    }

    private void cleanupDeployment() {
        ActiveDeployment deployment = ActiveDeployment.get();
        ActiveDeployment.clear();
        if (deployment != null && deployment.container() != null && deployment.container().isRunning()) {
            try {
                deployment.container().close();
            } catch (RuntimeException ignored) {
                // Best-effort container shutdown
            }
        }
        if (deployment != null && deployment.persistenceManager() != null) {
            try {
                deployment.persistenceManager().close();
            } catch (RuntimeException ignored) {
                // Best-effort persistence shutdown
            }
        }
        clearOwbSingletonIfPresent();
        if (previousModuleName == null) {
            System.clearProperty(MODULE_NAME_PROPERTY);
        } else {
            System.setProperty(MODULE_NAME_PROPERTY, previousModuleName);
        }
    }

    private static void clearOwbSingletonIfPresent() {
        ClassLoader cl = Thread.currentThread().getContextClassLoader();
        if (cl == null) {
            return;
        }
        try {
            Class<?> finder = Class.forName("org.apache.webbeans.config.WebBeansFinder", false, cl);
            finder.getMethod("clearInstances", Object.class).invoke(null, cl);
        } catch (ReflectiveOperationException ignored) {
            // OpenWebBeans not on classpath
        }
    }

    private static void addCoreInterceptors(Set<Class<?>> beanClasses) {
        beanClasses.add(EjbAsyncInterceptor.class);
        beanClasses.add(EjbStatelessPoolInterceptor.class);
        beanClasses.add(EjbSecurityInterceptor.class);
        beanClasses.add(EjbConcurrencyInterceptor.class);
        beanClasses.add(EjbTransactionInterceptor.class);
        beanClasses.add(EjbStatefulInterceptor.class);
        beanClasses.add(EjbXmlInterceptor.class);
    }

    private static EjbJarDescriptor collectArchiveContents(
            Archive<?> archive,
            ClassLoader classLoader,
            Set<Class<?>> beanClasses,
            Set<Class<?>> allArchiveClasses,
            List<TckPersistenceManager.PersistenceUnitSpec> persistenceUnits) {
        EjbJarDescriptor xmlDescriptor = EjbJarDescriptor.EMPTY;
        for (Map.Entry<ArchivePath, Node> entry : archive.getContent().entrySet()) {
            String path = entry.getKey().get();
            Asset asset = entry.getValue().getAsset();
            if (asset == null) {
                continue;
            }
            if (asset instanceof ArchiveAsset nestedArchive) {
                xmlDescriptor = xmlDescriptor.merge(collectArchiveContents(
                        nestedArchive.getArchive(), classLoader, beanClasses, allArchiveClasses, persistenceUnits));
                continue;
            }
            if (isEjbJarXml(path)) {
                xmlDescriptor = xmlDescriptor.merge(EjbJarXmlParser.parse(asset.openStream()));
                continue;
            }
            if (isWebXml(path)) {
                xmlDescriptor = xmlDescriptor.merge(EjbJarXmlParser.parseWebXml(asset.openStream()));
                continue;
            }
            if (isPersistenceXml(path)) {
                persistenceUnits.addAll(TckPersistenceManager.parsePersistenceXml(asset.openStream()));
                continue;
            }
            if (asset instanceof ClassAsset classAsset) {
                Class<?> cls = classAsset.getSource();
                allArchiveClasses.add(cls);
                considerBeanClass(cls, beanClasses);
            } else if (path.endsWith(".class")) {
                String className = toClassName(path);
                if (className != null) {
                    try {
                        Class<?> cls = Class.forName(className, false, classLoader);
                        allArchiveClasses.add(cls);
                        considerBeanClass(cls, beanClasses);
                    } catch (Throwable ignored) {
                        // Skip classes whose optional container dependencies (e.g., JSF/JSP) are absent
                    }
                }
            }
        }
        return xmlDescriptor;
    }

    private static boolean isEjbJarXml(String path) {
        return "/WEB-INF/ejb-jar.xml".equals(path) || "/META-INF/ejb-jar.xml".equals(path);
    }

    private static boolean isWebXml(String path) {
        return "/WEB-INF/web.xml".equals(path);
    }

    private static boolean isPersistenceXml(String path) {
        return "/META-INF/persistence.xml".equals(path) || "/WEB-INF/classes/META-INF/persistence.xml".equals(path);
    }

    private static String toClassName(String path) {
        String normalized = path.startsWith("/") ? path.substring(1) : path;
        if (normalized.startsWith("WEB-INF/classes/")) {
            normalized = normalized.substring("WEB-INF/classes/".length());
        }
        if (!normalized.endsWith(".class") || normalized.contains("module-info")) {
            return null;
        }
        return normalized.substring(0, normalized.length() - ".class".length()).replace('/', '.');
    }

    private static void considerBeanClass(Class<?> candidate, Set<Class<?>> beanClasses) {
        if (candidate == null
                || candidate.isInterface()
                || candidate.isAnnotation()
                || candidate.isEnum()
                || Modifier.isAbstract(candidate.getModifiers())) {
            return;
        }
        String name = candidate.getName();
        if (name.startsWith("com.sun.ts.lib.")
                || name.startsWith("com.sun.ts.tests.common.vehicle.")
                || name.startsWith("com.sun.ts.tests.common.base.")
                || name.endsWith(".Client")
                || name.endsWith(".JsfClient")
                || name.endsWith("Test")
                || name.endsWith("Vehicle")
                || name.endsWith("Delegate")
                || name.endsWith("Filter")
                || hasAncestorNamed(candidate, "com.sun.ts.tests.common.base.EETest")
                || hasAncestorNamed(candidate, "com.sun.ts.tests.ejb30.common.lite.EJBLiteClientBase")
                || hasAncestorNamed(candidate, "com.sun.ts.tests.ejb30.common.lite.EJBLiteJsfClientBase")) {
            return;
        }
        try {
            if (Throwable.class.isAssignableFrom(candidate)
                    || Servlet.class.isAssignableFrom(candidate)
                    || Filter.class.isAssignableFrom(candidate)) {
                return;
            }
            // Verify class linkage upfront before handing over to Weld bootstrap
            candidate.getDeclaredFields();
            candidate.getDeclaredMethods();
            candidate.getDeclaredConstructors();
            beanClasses.add(candidate);
        } catch (Throwable ignored) {
            // Skip unresolvable JSF/JSP vehicle helper classes
        }
    }

    private static boolean hasAncestorNamed(Class<?> candidate, String ancestorName) {
        for (Class<?> c = candidate; c != null && c != Object.class; c = c.getSuperclass()) {
            if (ancestorName.equals(c.getName())) {
                return true;
            }
        }
        return false;
    }

    private static String extractModuleName(String archiveName) {
        if (archiveName == null || archiveName.isBlank()) {
            return "default";
        }
        for (String suffix : new String[]{".war", ".jar", ".ear"}) {
            if (archiveName.endsWith(suffix)) {
                return archiveName.substring(0, archiveName.length() - suffix.length());
            }
        }
        return archiveName;
    }
}
