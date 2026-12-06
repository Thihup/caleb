package dev.thihup.caleb.tck.arquillian;

import org.jboss.arquillian.test.api.ArquillianResource;
import tck.arquillian.porting.lib.spi.AbstractTestArchiveProcessor;
import tck.arquillian.porting.lib.spi.TestArchiveProcessor;

import java.lang.annotation.Annotation;
import java.net.URL;

/**
 * Provides a no-op {@code TestArchiveProcessor} for TCK {@code @Deployment} methods
 * declaring {@code @ArquillianResource TestArchiveProcessor}.
 */
public class TestArchiveProcessorResourceProvider extends AbstractTestArchiveProcessor {

    public TestArchiveProcessorResourceProvider() {
    }

    @Override
    public boolean canProvide(Class<?> type) {
        return TestArchiveProcessor.class.isAssignableFrom(type);
    }

    @Override
    public Object lookup(ArquillianResource resource, Annotation... qualifiers) {
        return this;
    }

    @Override
    public void processClientArchive(org.jboss.shrinkwrap.api.spec.JavaArchive clientArchive,
                                     Class<?> testClass,
                                     URL sunXmlURL) {
    }

    @Override
    public void processEjbArchive(org.jboss.shrinkwrap.api.spec.JavaArchive ejbArchive,
                                  Class<?> testClass,
                                  URL sunXmlURL) {
    }

    @Override
    public void processWebArchive(org.jboss.shrinkwrap.api.spec.WebArchive webArchive,
                                  Class<?> testClass,
                                  URL sunXmlURL) {
    }

    @Override
    public void processRarArchive(org.jboss.shrinkwrap.api.spec.JavaArchive rarArchive,
                                  Class<?> testClass,
                                  URL sunXmlURL) {
    }

    @Override
    public void processParArchive(org.jboss.shrinkwrap.api.spec.JavaArchive parArchive,
                                  Class<?> testClass,
                                  URL sunXmlURL) {
    }

    @Override
    public void processEarArchive(org.jboss.shrinkwrap.api.spec.EnterpriseArchive earArchive,
                                  Class<?> testClass,
                                  URL sunXmlURL) {
    }
}
