package dev.thihup.ejb.core.cdi;

import dev.thihup.ejb.core.context.EjbSessionContext;
import dev.thihup.ejb.core.metadata.EjbBeanDescriptor;
import dev.thihup.ejb.core.metadata.EjbMetadataScanner;
import dev.thihup.ejb.core.metadata.SessionBeanType;
import dev.thihup.ejb.core.stateful.StatefulInstanceManager;
import dev.thihup.ejb.spi.AsyncExecutorProvider;
import dev.thihup.ejb.spi.NamingProvider;
import dev.thihup.ejb.spi.SecurityContextProvider;
import dev.thihup.ejb.spi.SpiLoader;
import dev.thihup.ejb.spi.TimerStoreProvider;
import dev.thihup.ejb.spi.TransactionProvider;
import jakarta.ejb.EJBContext;
import jakarta.ejb.SessionContext;
import jakarta.ejb.Singleton;
import jakarta.ejb.Stateful;
import jakarta.ejb.Stateless;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.ConversationScoped;
import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.context.RequestScoped;
import jakarta.enterprise.context.SessionScoped;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.spi.AfterBeanDiscovery;
import jakarta.enterprise.inject.spi.AfterDeploymentValidation;
import jakarta.enterprise.inject.spi.AnnotatedType;
import jakarta.enterprise.inject.spi.Bean;
import jakarta.enterprise.inject.spi.BeanManager;
import jakarta.enterprise.inject.spi.BeforeBeanDiscovery;
import jakarta.enterprise.inject.spi.BeforeShutdown;
import jakarta.enterprise.inject.spi.DeploymentException;
import jakarta.enterprise.inject.spi.Extension;
import jakarta.enterprise.inject.spi.ProcessAnnotatedType;
import jakarta.enterprise.inject.spi.WithAnnotations;
import jakarta.enterprise.inject.spi.configurator.AnnotatedTypeConfigurator;
import jakarta.enterprise.util.AnnotationLiteral;
import jakarta.transaction.UserTransaction;

import java.io.Serial;
import java.lang.annotation.Annotation;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * CDI {@link Extension} adapting Jakarta Enterprise Beans 4.0 Lite session beans
 * ({@code @Stateless}, {@code @Stateful}, {@code @Singleton}) into CDI beans with
 * container-managed lifecycle, concurrency, and context support.
 */
public class EjbLiteExtension implements Extension {

    private static final Annotation EJB_MANAGED_LITERAL = new EjbManagedLiteral();

    private final EjbRegistry registry = new EjbRegistry();
    private final StatefulInstanceManager statefulInstanceManager = new StatefulInstanceManager();
    private TransactionProvider transactionProvider;
    private SecurityContextProvider securityContextProvider;
    private NamingProvider namingProvider;
    private AsyncExecutorProvider asyncExecutorProvider;
    private TimerStoreProvider timerStoreProvider;

    public EjbLiteExtension() {
    }

    public void beforeBeanDiscovery(@Observes BeforeBeanDiscovery bbd) {
        bbd.addStereotype(Stateless.class, Dependent.Literal.INSTANCE);
        bbd.addStereotype(Stateful.class, Dependent.Literal.INSTANCE);
        bbd.addStereotype(Singleton.class, ApplicationScoped.Literal.INSTANCE);
    }

    public <T> void processAnnotatedType(
            @Observes @WithAnnotations({Stateless.class, Stateful.class, Singleton.class}) ProcessAnnotatedType<T> pat) {
        AnnotatedType<T> annotatedType = pat.getAnnotatedType();
        Class<T> beanClass = annotatedType.getJavaClass();
        if (beanClass.isInterface()) {
            return;
        }

        Optional<EjbBeanDescriptor> maybeDescriptor = EjbMetadataScanner.scan(beanClass);
        if (maybeDescriptor.isEmpty()) {
            return;
        }

        EjbBeanDescriptor descriptor = maybeDescriptor.get();
        registry.register(descriptor);

        AnnotatedTypeConfigurator<T> configurator = pat.configureAnnotatedType();
        configurator.add(EJB_MANAGED_LITERAL);

        if (!hasExplicitCdiScope(annotatedType)) {
            if (descriptor.type() == SessionBeanType.SINGLETON) {
                configurator.add(ApplicationScoped.Literal.INSTANCE);
            } else {
                configurator.add(Dependent.Literal.INSTANCE);
            }
        }
    }

    public void afterBeanDiscovery(@Observes AfterBeanDiscovery abd, BeanManager beanManager) {
        ClassLoader cl = Thread.currentThread().getContextClassLoader();
        this.transactionProvider = SpiLoader.loadHighestPriority(TransactionProvider.class, TransactionProvider::priority, cl);
        this.securityContextProvider = SpiLoader.loadHighestPriority(SecurityContextProvider.class, SecurityContextProvider::priority, cl);
        this.namingProvider = SpiLoader.loadHighestPriority(NamingProvider.class, NamingProvider::priority, cl);
        this.asyncExecutorProvider = SpiLoader.loadHighestPriority(AsyncExecutorProvider.class, AsyncExecutorProvider::priority, cl);
        this.timerStoreProvider = SpiLoader.loadHighestPriority(TimerStoreProvider.class, TimerStoreProvider::priority, cl);

        abd.addBean()
                .beanClass(EjbRegistry.class)
                .types(EjbRegistry.class, Object.class)
                .scope(ApplicationScoped.class)
                .createWith(ctx -> registry);

        abd.addBean()
                .beanClass(StatefulInstanceManager.class)
                .types(StatefulInstanceManager.class, Object.class)
                .scope(ApplicationScoped.class)
                .createWith(ctx -> statefulInstanceManager);

        abd.addBean()
                .beanClass(TransactionProvider.class)
                .types(TransactionProvider.class, Object.class)
                .scope(ApplicationScoped.class)
                .createWith(ctx -> transactionProvider);

        SessionContext sessionContext = new EjbSessionContext(
                transactionProvider, securityContextProvider, namingProvider, beanManager);
        abd.addBean()
                .beanClass(EjbSessionContext.class)
                .types(SessionContext.class, EJBContext.class, Object.class)
                .scope(ApplicationScoped.class)
                .createWith(ctx -> sessionContext);

        if (beanManager.getBeans(UserTransaction.class).isEmpty()) {
            abd.addBean()
                    .beanClass(UserTransaction.class)
                    .types(UserTransaction.class, Object.class)
                    .scope(ApplicationScoped.class)
                    .createWith(ctx -> transactionProvider.getUserTransaction());
        }
    }

    public void afterDeploymentValidation(@Observes AfterDeploymentValidation adv, BeanManager beanManager) {
        Map<String, VisitState> states = new HashMap<>();
        try {
            for (EjbBeanDescriptor descriptor : registry.allDescriptors()) {
                if (descriptor.type() == SessionBeanType.SINGLETON && descriptor.startup()) {
                    initializeSingletonWithDependencies(descriptor, states, beanManager);
                }
            }
        } catch (RuntimeException ex) {
            adv.addDeploymentProblem(new DeploymentException("Failed to initialize @Startup @Singleton EJB", ex));
        }
    }

    public void beforeShutdown(@Observes BeforeShutdown bs) {
        if (asyncExecutorProvider != null) {
            asyncExecutorProvider.shutdown();
        }
        if (timerStoreProvider != null) {
            timerStoreProvider.shutdown();
        }
    }

    private void initializeSingletonWithDependencies(EjbBeanDescriptor descriptor,
                                                     Map<String, VisitState> states,
                                                     BeanManager beanManager) {
        String name = descriptor.ejbName();
        VisitState state = states.getOrDefault(name, VisitState.UNVISITED);
        if (state == VisitState.VISITED) {
            return;
        }
        if (state == VisitState.VISITING) {
            throw new IllegalStateException("Circular @DependsOn dependency detected involving @Singleton EJB: " + name);
        }

        states.put(name, VisitState.VISITING);
        for (String dependencyName : descriptor.dependsOn()) {
            EjbBeanDescriptor dependency = registry.findByName(dependencyName)
                    .orElseThrow(() -> new IllegalStateException(
                            "@Singleton " + name + " @DependsOn unknown EJB '" + dependencyName + "'"));
            if (dependency.type() != SessionBeanType.SINGLETON) {
                throw new IllegalStateException("@DependsOn target '" + dependencyName
                        + "' on " + name + " must be a @Singleton EJB");
            }
            initializeSingletonWithDependencies(dependency, states, beanManager);
        }

        Bean<?> bean = beanManager.resolve(beanManager.getBeans(descriptor.beanClass()));
        Object reference = beanManager.getReference(bean, descriptor.beanClass(), beanManager.createCreationalContext(bean));
        // Invoking a harmless method on the client proxy forces Weld to instantiate the @ApplicationScoped bean
        // and execute its @PostConstruct callback deterministically at startup.
        reference.toString();

        states.put(name, VisitState.VISITED);
    }

    private static boolean hasExplicitCdiScope(AnnotatedType<?> annotatedType) {
        return annotatedType.isAnnotationPresent(ApplicationScoped.class)
                || annotatedType.isAnnotationPresent(RequestScoped.class)
                || annotatedType.isAnnotationPresent(SessionScoped.class)
                || annotatedType.isAnnotationPresent(ConversationScoped.class)
                || annotatedType.isAnnotationPresent(Dependent.class);
    }

    private enum VisitState {
        UNVISITED,
        VISITING,
        VISITED
    }

    private static final class EjbManagedLiteral extends AnnotationLiteral<EjbManaged> implements EjbManaged {
        @Serial
        private static final long serialVersionUID = 1L;
    }
}
