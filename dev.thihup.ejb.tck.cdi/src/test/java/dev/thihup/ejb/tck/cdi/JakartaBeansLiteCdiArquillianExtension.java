package dev.thihup.ejb.tck.cdi;

import org.jboss.arquillian.container.spi.client.container.DeployableContainer;
import org.jboss.arquillian.core.spi.LoadableExtension;
import org.jboss.arquillian.test.spi.TestEnricher;

public class JakartaBeansLiteCdiArquillianExtension implements LoadableExtension {

    @Override
    public void register(ExtensionBuilder builder) {
        builder.service(DeployableContainer.class, JakartaBeansLiteCdiContainer.class);
        builder.service(TestEnricher.class, CdiTestEnricher.class);
    }
}
