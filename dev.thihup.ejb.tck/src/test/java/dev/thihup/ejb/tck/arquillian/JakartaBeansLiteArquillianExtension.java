package dev.thihup.ejb.tck.arquillian;

import org.jboss.arquillian.container.spi.client.container.DeployableContainer;
import org.jboss.arquillian.container.test.spi.client.protocol.Protocol;
import org.jboss.arquillian.core.spi.LoadableExtension;
import org.jboss.arquillian.test.spi.enricher.resource.ResourceProvider;

/**
 * Registers the embedded Jakarta Beans Lite TCK container, in-JVM {@code javatest} protocol,
 * and {@code TestArchiveProcessor} provider with Arquillian.
 */
public class JakartaBeansLiteArquillianExtension implements LoadableExtension {

    public JakartaBeansLiteArquillianExtension() {
    }

    @Override
    public void register(ExtensionBuilder builder) {
        builder.service(DeployableContainer.class, JakartaBeansLiteContainer.class);
        builder.service(Protocol.class, JakartaBeansLiteProtocol.class);
        builder.service(ResourceProvider.class, TestArchiveProcessorResourceProvider.class);
    }
}
