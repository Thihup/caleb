package dev.thihup.caleb.tck.arquillian;

import dev.thihup.caleb.core.cdi.EjbRegistry;
import dev.thihup.caleb.core.context.EjbInvocationContext;
import dev.thihup.caleb.spi.NamingProvider;
import dev.thihup.caleb.spi.TransactionProvider;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.spi.CreationalContext;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.spi.AfterBeanDiscovery;
import jakarta.enterprise.inject.spi.AfterDeploymentValidation;
import jakarta.enterprise.inject.spi.Bean;
import jakarta.enterprise.inject.spi.BeanManager;
import jakarta.enterprise.inject.spi.Extension;
import jakarta.enterprise.inject.spi.InjectionPoint;
import jakarta.enterprise.inject.spi.InjectionTarget;
import jakarta.enterprise.inject.spi.ProcessInjectionTarget;
import jakarta.interceptor.Interceptor;

import java.util.Set;

/**
 * CDI {@link Extension} used exclusively in the TCK harness to bind {@code @DataSourceDefinition} /
 * XML {@code <data-source>} entries, bootstrap Hibernate ORM persistence units, and inject
 * {@code @PersistenceContext} / {@code @PersistenceUnit} into EJB and CDI beans.
 */
final class TckPersistenceExtension implements Extension {

    private final TckPersistenceManager persistenceManager;
    private final String moduleName;
    private final ClassLoader classLoader;

    TckPersistenceExtension(TckPersistenceManager persistenceManager,
                            String moduleName,
                            ClassLoader classLoader) {
        this.persistenceManager = persistenceManager;
        this.moduleName = moduleName;
        this.classLoader = classLoader;
    }

    public <X> void processInjectionTarget(@Observes @Priority(Interceptor.Priority.APPLICATION + 100) ProcessInjectionTarget<X> pit) {
        Class<?> javaClass = pit.getAnnotatedType().getJavaClass();
        if (!TckPersistenceManager.hasPersistenceAnnotations(javaClass)) {
            return;
        }
        InjectionTarget<X> delegate = pit.getInjectionTarget();
        pit.setInjectionTarget(new PersistenceInjectionTarget<>(delegate, persistenceManager));
    }

    public void afterBeanDiscovery(@Observes AfterBeanDiscovery abd) {
        TckManagedPropertyProducer.registerBean(abd);
    }

    public void afterDeploymentValidation(
            @Observes @Priority(Interceptor.Priority.APPLICATION - 100) AfterDeploymentValidation adv,
            BeanManager beanManager) {
        EjbRegistry registry = resolveSingle(beanManager, EjbRegistry.class);
        NamingProvider namingProvider = resolveSingle(beanManager, NamingProvider.class);
        TransactionProvider transactionProvider = resolveSingle(beanManager, TransactionProvider.class);
        persistenceManager.initialize(namingProvider, transactionProvider);
        ActiveDeployment.set(new ActiveDeployment(
                null,
                beanManager,
                registry,
                namingProvider,
                transactionProvider,
                moduleName,
                classLoader,
                persistenceManager
        ));
    }

    private static <T> T resolveSingle(BeanManager beanManager, Class<T> type) {
        Set<Bean<?>> beans = beanManager.getBeans(type);
        if (beans.isEmpty()) {
            return null;
        }
        Bean<?> bean = beanManager.resolve(beans);
        return type.cast(beanManager.getReference(bean, type, beanManager.createCreationalContext(bean)));
    }

    private static final class PersistenceInjectionTarget<X> implements InjectionTarget<X> {
        private final InjectionTarget<X> delegate;
        private final TckPersistenceManager persistenceManager;

        private PersistenceInjectionTarget(InjectionTarget<X> delegate, TckPersistenceManager persistenceManager) {
            this.delegate = delegate;
            this.persistenceManager = persistenceManager;
        }

        @Override
        public void inject(X instance, CreationalContext<X> ctx) {
            delegate.inject(instance, ctx);
            persistenceManager.injectPersistence(EjbInvocationContext.unwrapProxyInstance(instance));
        }

        @Override
        public void postConstruct(X instance) {
            delegate.postConstruct(instance);
        }

        @Override
        public void preDestroy(X instance) {
            delegate.preDestroy(instance);
        }

        @Override
        public X produce(CreationalContext<X> ctx) {
            return delegate.produce(ctx);
        }

        @Override
        public void dispose(X instance) {
            delegate.dispose(instance);
        }

        @Override
        public Set<InjectionPoint> getInjectionPoints() {
            return delegate.getInjectionPoints();
        }
    }
}
