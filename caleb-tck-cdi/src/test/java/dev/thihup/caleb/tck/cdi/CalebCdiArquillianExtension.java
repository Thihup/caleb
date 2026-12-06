package dev.thihup.caleb.tck.cdi;

import org.jboss.arquillian.container.spi.client.container.DeployableContainer;
import org.jboss.arquillian.core.spi.LoadableExtension;
import org.jboss.arquillian.test.spi.TestEnricher;

public class CalebCdiArquillianExtension implements LoadableExtension {

    @Override
    public void register(ExtensionBuilder builder) {
        builder.service(DeployableContainer.class, CalebCdiContainer.class);
        builder.service(TestEnricher.class, CdiTestEnricher.class);
    }
}
