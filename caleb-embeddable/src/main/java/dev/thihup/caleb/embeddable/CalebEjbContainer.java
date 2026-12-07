package dev.thihup.caleb.embeddable;

import dev.thihup.caleb.spi.NamingProvider;
import jakarta.ejb.embeddable.EJBContainer;
import jakarta.enterprise.inject.se.SeContainer;

import javax.naming.Context;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * CalEB {@link EJBContainer} implementation backed by a CDI {@link SeContainer}
 * and CalEB's {@link NamingProvider}.
 */
public class CalebEjbContainer extends EJBContainer {

    static final String MODULE_NAME_PROPERTY = "dev.thihup.caleb.moduleName";

    private final SeContainer seContainer;
    private final NamingProvider namingProvider;
    private final String appName;
    private final String moduleName;
    private final String previousModuleName;
    private final AtomicBoolean closed = new AtomicBoolean(false);

    CalebEjbContainer(SeContainer seContainer,
                      NamingProvider namingProvider,
                      String appName,
                      String moduleName,
                      String previousModuleName) {
        this.seContainer = Objects.requireNonNull(seContainer, "seContainer");
        this.namingProvider = Objects.requireNonNull(namingProvider, "namingProvider");
        this.appName = appName;
        this.moduleName = moduleName;
        this.previousModuleName = previousModuleName;
    }

    @Override
    public Context getContext() {
        if (closed.get() || !seContainer.isRunning()) {
            throw new IllegalStateException("EJBContainer has been closed");
        }
        return new NamingProviderContext(namingProvider, appName, moduleName);
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        try {
            if (seContainer.isRunning()) {
                seContainer.close();
            }
        } finally {
            clearOwbSingletonIfPresent();
            if (previousModuleName == null) {
                System.clearProperty(MODULE_NAME_PROPERTY);
            } else {
                System.setProperty(MODULE_NAME_PROPERTY, previousModuleName);
            }
        }
    }

    /**
     * Returns whether this container is still open and running.
     *
     * @return {@code true} if not yet closed and the underlying CDI container is running
     */
    public boolean isOpen() {
        return !closed.get() && seContainer.isRunning();
    }

    /**
     * Returns the underlying CDI {@link SeContainer} managed by this embeddable EJB container.
     *
     * @return the underlying {@link SeContainer}
     * @throws IllegalStateException if this container has been closed
     */
    public SeContainer getSeContainer() {
        if (closed.get() || !seContainer.isRunning()) {
            throw new IllegalStateException("EJBContainer has been closed");
        }
        return seContainer;
    }

    private static void clearOwbSingletonIfPresent() {
        ClassLoader cl = Thread.currentThread().getContextClassLoader();
        if (cl == null) {
            cl = CalebEjbContainer.class.getClassLoader();
        }
        if (cl == null) {
            return;
        }
        try {
            Class<?> finder = Class.forName("org.apache.webbeans.config.WebBeansFinder", false, cl);
            finder.getMethod("clearInstances", Object.class).invoke(null, cl);
        } catch (ReflectiveOperationException ignored) {
            // Apache OpenWebBeans is not on the classpath
        }
    }
}
