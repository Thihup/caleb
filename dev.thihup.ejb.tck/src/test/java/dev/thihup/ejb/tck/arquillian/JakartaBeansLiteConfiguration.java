package dev.thihup.ejb.tck.arquillian;

import org.jboss.arquillian.container.spi.client.container.ContainerConfiguration;

/**
 * Arquillian {@link ContainerConfiguration} for the embedded Jakarta Beans Lite TCK container.
 */
public class JakartaBeansLiteConfiguration implements ContainerConfiguration {

    public JakartaBeansLiteConfiguration() {
    }

    @Override
    public void validate() {
        // No required configuration properties
    }
}
