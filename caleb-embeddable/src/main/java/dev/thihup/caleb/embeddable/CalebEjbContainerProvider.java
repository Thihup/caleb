package dev.thihup.caleb.embeddable;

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
import dev.thihup.caleb.spi.NamingProvider;
import jakarta.ejb.EJBException;
import jakarta.ejb.embeddable.EJBContainer;
import jakarta.ejb.spi.EJBContainerProvider;
import jakarta.enterprise.inject.se.SeContainer;
import jakarta.enterprise.inject.se.SeContainerInitializer;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;

/**
 * {@link EJBContainerProvider} implementation bootstrapping CalEB's Jakarta Enterprise Beans 4.0 Lite
 * runtime on top of CDI SE ({@link SeContainerInitializer}).
 *
 * <p>Supported standard properties:
 * <ul>
 *   <li>{@link EJBContainer#PROVIDER}: must match {@link CalebEjbContainerProvider} if specified</li>
 *   <li>{@link EJBContainer#APP_NAME}: application name bound in portable JNDI</li>
 *   <li>{@link EJBContainer#MODULES}: {@code String}, {@code String[]}, {@code File}, or {@code File[]}
 *       specifying module names, class directories, or JAR archives to scan</li>
 * </ul>
 *
 * <p>CalEB-specific convenience property:
 * <ul>
 *   <li>{@link #BEAN_CLASSES}: {@code Class<?>}, {@code Class<?>[]}, or {@code Collection<Class<?>>}
 *       for explicit programmatic bean registration without classpath scanning</li>
 * </ul>
 */
public class CalebEjbContainerProvider implements EJBContainerProvider {

    /**
     * Optional CalEB property accepting {@code Class<?>}, {@code Class<?>[]}, or
     * {@code Collection<Class<?>>} to boot an isolated container with explicit bean classes.
     */
    public static final String BEAN_CLASSES = "dev.thihup.caleb.embeddable.beanClasses";

    public CalebEjbContainerProvider() {
    }

    @Override
    public EJBContainer createEJBContainer(Map<?, ?> properties) throws EJBException {
        if (!matchesProvider(properties)) {
            return null;
        }

        String appName = getStringProperty(properties, EJBContainer.APP_NAME);
        String moduleName = resolveModuleName(properties, appName);
        String previousModuleName = System.getProperty(CalebEjbContainer.MODULE_NAME_PROPERTY);
        System.setProperty(CalebEjbContainer.MODULE_NAME_PROPERTY, moduleName);

        SeContainer seContainer = null;
        try {
            Set<Class<?>> explicitClasses = new LinkedHashSet<>();
            EjbJarDescriptor xmlDescriptor = collectExplicitClassesAndDescriptors(properties, explicitClasses);

            SeContainerInitializer initializer = SeContainerInitializer.newInstance();
            if (!explicitClasses.isEmpty()) {
                initializer.disableDiscovery();
                addCoreInterceptors(explicitClasses);
                initializer.addExtensions(xmlDescriptor != null
                        ? new EjbLiteExtension(xmlDescriptor)
                        : new EjbLiteExtension());
                initializer.addBeanClasses(explicitClasses.toArray(Class<?>[]::new));
            }

            seContainer = initializer.initialize();
            NamingProvider namingProvider = seContainer.select(NamingProvider.class).get();
            if (appName != null && !appName.isEmpty()) {
                namingProvider.bind("java:app/AppName", appName);
            }
            return new CalebEjbContainer(seContainer, namingProvider, appName, moduleName, previousModuleName);
        } catch (Throwable ex) {
            if (seContainer != null && seContainer.isRunning()) {
                try {
                    seContainer.close();
                } catch (RuntimeException ignored) {
                    // Best-effort cleanup
                }
            }
            if (previousModuleName == null) {
                System.clearProperty(CalebEjbContainer.MODULE_NAME_PROPERTY);
            } else {
                System.setProperty(CalebEjbContainer.MODULE_NAME_PROPERTY, previousModuleName);
            }
            if (ex instanceof EJBException ejbEx) {
                throw ejbEx;
            }
            if (ex instanceof Exception checkedOrRuntime) {
                throw new EJBException("Failed to create CalEB EJBContainer", checkedOrRuntime);
            }
            throw new EJBException("Failed to create CalEB EJBContainer: " + ex.getMessage());
        }
    }

    private static boolean matchesProvider(Map<?, ?> properties) {
        if (properties == null) {
            return true;
        }
        Object providerProp = properties.get(EJBContainer.PROVIDER);
        if (providerProp == null) {
            return true;
        }
        String requested = providerProp.toString().trim();
        return requested.isEmpty() || CalebEjbContainerProvider.class.getName().equals(requested);
    }

    private static String getStringProperty(Map<?, ?> properties, String key) {
        if (properties == null) {
            return null;
        }
        Object val = properties.get(key);
        if (val == null) {
            return null;
        }
        String str = val.toString().trim();
        return str.isEmpty() ? null : str;
    }

    private static String resolveModuleName(Map<?, ?> properties, String appName) {
        if (properties != null) {
            Object modules = properties.get(EJBContainer.MODULES);
            if (modules instanceof String str && !str.isBlank()) {
                return str.trim();
            }
            if (modules instanceof String[] arr && arr.length > 0 && arr[0] != null && !arr[0].isBlank()) {
                return arr[0].trim();
            }
            if (modules instanceof File file) {
                return stripExtension(file.getName());
            }
            if (modules instanceof File[] files && files.length > 0 && files[0] != null) {
                return stripExtension(files[0].getName());
            }
        }
        if (appName != null && !appName.isEmpty()) {
            return appName;
        }
        return "default";
    }

    private static String stripExtension(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return "default";
        }
        int dot = fileName.lastIndexOf('.');
        return dot > 0 ? fileName.substring(0, dot) : fileName;
    }

    private static EjbJarDescriptor collectExplicitClassesAndDescriptors(
            Map<?, ?> properties,
            Set<Class<?>> targetClasses) throws IOException {
        if (properties == null) {
            return null;
        }
        EjbJarDescriptor merged = null;

        Object beanClassesProp = properties.get(BEAN_CLASSES);
        if (beanClassesProp != null) {
            addBeanClassesFromValue(beanClassesProp, targetClasses);
        }

        Object modulesProp = properties.get(EJBContainer.MODULES);
        if (modulesProp instanceof File file) {
            merged = mergeDescriptors(merged, scanModuleFile(file, targetClasses));
        } else if (modulesProp instanceof File[] files) {
            for (File file : files) {
                if (file != null) {
                    merged = mergeDescriptors(merged, scanModuleFile(file, targetClasses));
                }
            }
        } else if (modulesProp instanceof Class<?> || modulesProp instanceof Class<?>[]) {
            addBeanClassesFromValue(modulesProp, targetClasses);
        }
        return merged;
    }

    private static void addBeanClassesFromValue(Object value, Set<Class<?>> target) {
        if (value instanceof Class<?> cls) {
            target.add(cls);
        } else if (value instanceof Class<?>[] arr) {
            for (Class<?> cls : arr) {
                if (cls != null) {
                    target.add(cls);
                }
            }
        } else if (value instanceof Collection<?> col) {
            for (Object item : col) {
                if (item instanceof Class<?> cls) {
                    target.add(cls);
                }
            }
        } else {
            throw new EJBException("Unsupported value for " + BEAN_CLASSES + ": " + value.getClass().getName());
        }
    }

    private static EjbJarDescriptor scanModuleFile(File file, Set<Class<?>> targetClasses) throws IOException {
        if (!file.exists()) {
            throw new EJBException("EJB module path does not exist: " + file);
        }
        ClassLoader cl = Thread.currentThread().getContextClassLoader();
        if (cl == null) {
            cl = CalebEjbContainerProvider.class.getClassLoader();
        }
        EjbJarDescriptor descriptor = null;
        if (file.isDirectory()) {
            Path root = file.toPath();
            Path ejbJarXml = root.resolve("META-INF/ejb-jar.xml");
            if (Files.isRegularFile(ejbJarXml)) {
                try (InputStream in = Files.newInputStream(ejbJarXml)) {
                    descriptor = mergeDescriptors(descriptor, EjbJarXmlParser.parse(in));
                }
            }
            try (Stream<Path> walk = Files.walk(root)) {
                for (Path p : walk.filter(Files::isRegularFile).toList()) {
                    String rel = root.relativize(p).toString().replace('\\', '/');
                    if (rel.endsWith(".class") && !"module-info.class".equals(rel) && !rel.endsWith("/package-info.class")) {
                        loadIfConcreteBean(rel, cl, targetClasses);
                    }
                }
            }
        } else if (file.getName().endsWith(".jar")) {
            try (JarFile jarFile = new JarFile(file)) {
                Enumeration<JarEntry> entries = jarFile.entries();
                while (entries.hasMoreElements()) {
                    JarEntry entry = entries.nextElement();
                    String name = entry.getName();
                    if ("META-INF/ejb-jar.xml".equals(name)) {
                        try (InputStream in = jarFile.getInputStream(entry)) {
                            descriptor = mergeDescriptors(descriptor, EjbJarXmlParser.parse(in));
                        }
                    } else if (name.endsWith(".class") && !"module-info.class".equals(name) && !name.endsWith("/package-info.class")) {
                        loadIfConcreteBean(name, cl, targetClasses);
                    }
                }
            }
        }
        return descriptor;
    }

    private static void loadIfConcreteBean(String relativeClassPath, ClassLoader cl, Set<Class<?>> target) {
        String className = relativeClassPath.substring(0, relativeClassPath.length() - ".class".length()).replace('/', '.');
        try {
            Class<?> cls = Class.forName(className, false, cl);
            if (!cls.isInterface() && !cls.isAnnotation() && !cls.isEnum()
                    && !Modifier.isAbstract(cls.getModifiers())) {
                target.add(cls);
            }
        } catch (Throwable ignored) {
            // Skip unloadable helper classes
        }
    }

    private static EjbJarDescriptor mergeDescriptors(EjbJarDescriptor current, EjbJarDescriptor next) {
        if (next == null) {
            return current;
        }
        return current == null ? next : current.merge(next);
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
}
