package dev.thihup.caleb.servlet;

import dev.thihup.caleb.spi.DeploymentDescriptorProvider;
import jakarta.servlet.ServletContext;

import java.io.InputStream;
import java.util.List;

/**
 * Discovers {@code /WEB-INF/ejb-jar.xml} inside Servlet deployments via {@link ServletContext}.
 */
public class WebInfDescriptorProvider implements DeploymentDescriptorProvider {

    public WebInfDescriptorProvider() {
    }

    @Override
    public int priority() {
        return 100;
    }

    @Override
    public List<InputStream> openEjbJarDescriptors(ClassLoader classLoader) {
        ServletContext servletContext = ServletEjbBridgeListener.currentServletContext();
        if (servletContext == null) {
            return List.of();
        }
        InputStream stream = servletContext.getResourceAsStream("/WEB-INF/ejb-jar.xml");
        return stream != null ? List.of(stream) : List.of();
    }
}
