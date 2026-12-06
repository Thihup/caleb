package dev.thihup.caleb.tck.arquillian;

import org.jboss.arquillian.container.spi.client.container.DeployableContainer;
import org.jboss.arquillian.container.test.spi.client.protocol.Protocol;
import org.jboss.arquillian.core.spi.LoadableExtension;
import org.jboss.arquillian.test.spi.enricher.resource.ResourceProvider;

/**
 * Registers the embedded CalEB TCK container, in-JVM {@code javatest} protocol,
 * and {@code TestArchiveProcessor} provider with Arquillian.
 */
public class CalebArquillianExtension implements LoadableExtension {

    public CalebArquillianExtension() {
    }

    @Override
    public void register(ExtensionBuilder builder) {
        builder.service(DeployableContainer.class, CalebContainer.class);
        builder.service(Protocol.class, CalebProtocol.class);
        builder.service(ResourceProvider.class, TestArchiveProcessorResourceProvider.class);
    }
}
