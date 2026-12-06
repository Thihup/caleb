package dev.thihup.caleb.core.provider;

import dev.thihup.caleb.spi.DeploymentDescriptorProvider;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URL;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;

/**
 * Discovers {@code META-INF/ejb-jar.xml} deployment descriptors from the classpath/module path.
 */
public class MetaInfDescriptorProvider implements DeploymentDescriptorProvider {

    public MetaInfDescriptorProvider() {
    }

    @Override
    public int priority() {
        return 0;
    }

    @Override
    public List<InputStream> openEjbJarDescriptors(ClassLoader classLoader) {
        ClassLoader loader = classLoader != null ? classLoader : MetaInfDescriptorProvider.class.getClassLoader();
        List<InputStream> streams = new ArrayList<>();
        try {
            Enumeration<URL> urls = loader.getResources("META-INF/ejb-jar.xml");
            while (urls.hasMoreElements()) {
                streams.add(urls.nextElement().openStream());
            }
        } catch (IOException ex) {
            throw new UncheckedIOException("Failed to scan META-INF/ejb-jar.xml descriptors", ex);
        }
        return streams;
    }
}
