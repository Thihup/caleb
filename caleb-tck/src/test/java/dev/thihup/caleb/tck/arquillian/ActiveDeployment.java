package dev.thihup.caleb.tck.arquillian;

import dev.thihup.caleb.core.cdi.EjbRegistry;
import dev.thihup.caleb.spi.NamingProvider;
import dev.thihup.caleb.spi.TransactionProvider;
import jakarta.enterprise.inject.se.SeContainer;
import jakarta.enterprise.inject.spi.BeanManager;

import java.util.concurrent.atomic.AtomicReference;

/**
 * Holds references to the currently deployed TCK archive's CDI container and EJB SPIs.
 */
public final class ActiveDeployment {

    private static final AtomicReference<ActiveDeployment> CURRENT = new AtomicReference<>();

    private final SeContainer container;
    private final BeanManager beanManager;
    private final EjbRegistry registry;
    private final NamingProvider namingProvider;
    private final TransactionProvider transactionProvider;
    private final String moduleName;
    private final ClassLoader classLoader;
    private final TckPersistenceManager persistenceManager;

    public ActiveDeployment(SeContainer container,
                            BeanManager beanManager,
                            EjbRegistry registry,
                            NamingProvider namingProvider,
                            TransactionProvider transactionProvider,
                            String moduleName,
                            ClassLoader classLoader,
                            TckPersistenceManager persistenceManager) {
        this.container = container;
        this.beanManager = beanManager;
        this.registry = registry;
        this.namingProvider = namingProvider;
        this.transactionProvider = transactionProvider;
        this.moduleName = moduleName;
        this.classLoader = classLoader;
        this.persistenceManager = persistenceManager;
    }

    public static void set(ActiveDeployment deployment) {
        CURRENT.set(deployment);
    }

    public static ActiveDeployment get() {
        return CURRENT.get();
    }

    public static void clear() {
        CURRENT.set(null);
    }

    public SeContainer container() {
        return container;
    }

    public BeanManager beanManager() {
        return beanManager;
    }

    public EjbRegistry registry() {
        return registry;
    }

    public NamingProvider namingProvider() {
        return namingProvider;
    }

    public TransactionProvider transactionProvider() {
        return transactionProvider;
    }

    public String moduleName() {
        return moduleName;
    }

    public ClassLoader classLoader() {
        return classLoader;
    }

    TckPersistenceManager persistenceManager() {
        return persistenceManager;
    }
}
