package dev.thihup.caleb.spi;

import java.io.InputStream;
import java.util.List;

/**
 * Service Provider Interface for discovering {@code ejb-jar.xml} deployment descriptors
 * (such as {@code META-INF/ejb-jar.xml} or {@code WEB-INF/ejb-jar.xml}).
 */
public interface DeploymentDescriptorProvider {

    int priority();

    List<InputStream> openEjbJarDescriptors(ClassLoader classLoader);
}
