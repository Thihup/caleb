package dev.thihup.caleb.tests.owb;

import org.apache.webbeans.config.WebBeansFinder;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

/**
 * Ensures OpenWebBeans clears any partially registered {@code SingletonService} state
 * after tests that intentionally trigger CDI {@code DefinitionException} or {@code DeploymentException}.
 */
public class OwbCleanupExtension implements AfterEachCallback {

    @Override
    public void afterEach(ExtensionContext context) {
        ClassLoader cl = Thread.currentThread().getContextClassLoader();
        if (cl != null) {
            WebBeansFinder.clearInstances(cl);
        }
    }
}
