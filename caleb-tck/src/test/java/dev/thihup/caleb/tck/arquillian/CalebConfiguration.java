package dev.thihup.caleb.tck.arquillian;

import org.jboss.arquillian.container.spi.client.container.ContainerConfiguration;

/**
 * Arquillian {@link ContainerConfiguration} for the embedded CalEB TCK container.
 */
public class CalebConfiguration implements ContainerConfiguration {

    public CalebConfiguration() {
    }

    @Override
    public void validate() {
        // No required configuration properties
    }
}
