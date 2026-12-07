package dev.thihup.caleb.tck.arquillian;

import dev.thihup.caleb.core.cdi.EjbInjectionTarget;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.control.RequestContextController;
import jakarta.enterprise.context.spi.CreationalContext;
import jakarta.enterprise.inject.spi.AnnotatedType;
import jakarta.enterprise.inject.spi.Bean;
import jakarta.enterprise.inject.spi.BeanManager;
import jakarta.enterprise.inject.spi.InjectionTarget;
import org.jboss.arquillian.container.spi.client.protocol.ProtocolDescription;
import org.jboss.arquillian.container.spi.client.protocol.metadata.ProtocolMetaData;
import org.jboss.arquillian.container.test.spi.ContainerMethodExecutor;
import org.jboss.arquillian.container.test.spi.client.deployment.DeploymentPackager;
import org.jboss.arquillian.container.test.spi.client.protocol.Protocol;
import org.jboss.arquillian.container.test.spi.command.CommandCallback;
import org.jboss.arquillian.test.spi.TestMethodExecutor;
import org.jboss.arquillian.test.spi.TestResult;

import java.lang.annotation.Annotation;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/**
 * In-JVM Arquillian {@link Protocol} registered under {@code "javatest"} so official EJB TCK
 * {@code @OverProtocol("javatest")} tests execute directly inside the deployed Weld SE / EJB Lite container.
 */
public class CalebProtocol implements Protocol<CalebProtocolConfiguration> {

    public CalebProtocol() {
    }

    @Override
    public Class<CalebProtocolConfiguration> getProtocolConfigurationClass() {
        return CalebProtocolConfiguration.class;
    }

    @Override
    public ProtocolDescription getDescription() {
        return new ProtocolDescription("javatest");
    }

    @Override
    public DeploymentPackager getPackager() {
        return (deployment, processors) -> deployment.getApplicationArchive();
    }

    @Override
    public ContainerMethodExecutor getExecutor(CalebProtocolConfiguration protocolConfiguration,
                                               ProtocolMetaData metaData,
                                               CommandCallback callback) {
        return CalebProtocol::executeTestMethod;
    }

    private static TestResult executeTestMethod(TestMethodExecutor testMethodExecutor) {
        ActiveDeployment deployment = ActiveDeployment.get();
        if (deployment == null) {
            return TestResult.failed(new IllegalStateException("No active CalEB deployment"));
        }

        BeanManager beanManager = deployment.beanManager();
        RequestContextController requestContext = resolveRequestContextController(beanManager);
        boolean activated = requestContext != null && requestContext.activate();

        Object testInstance = testMethodExecutor.getInstance();
        String methodName = testMethodExecutor.getMethod() != null
                ? testMethodExecutor.getMethod().getName()
                : "test";
        TckManagedPropertyProducer.setCurrentTestName(methodName);
        InvocationHolder<?> lifecycle = null;
        try {
            if (testInstance != null) {
                invokeOptionalSetter(testInstance, "setModuleName", deployment.moduleName());
                lifecycle = prepareAndInject(deployment, beanManager, testInstance);
                Properties setupProps = new Properties();
                setupProps.setProperty("testName", methodName + resolveVehicleSuffix(testInstance.getClass()));
                setupProps.setProperty("vehicle_archive_name", deployment.moduleName());
                invokeOptionalSetup(testInstance, setupProps);
            }
            testMethodExecutor.invoke();
            return TestResult.passed();
        } catch (Throwable ex) {
            return TestResult.failed(ex);
        } finally {
            TckManagedPropertyProducer.clearCurrentTestName();
            if (testInstance != null) {
                invokeOptionalCleanup(testInstance);
            }
            if (lifecycle != null) {
                try {
                    lifecycle.dispose();
                } catch (RuntimeException ignored) {
                    // Best-effort PreDestroy cleanup
                }
            }
            if (activated) {
                try {
                    requestContext.deactivate();
                } catch (RuntimeException ignored) {
                    // Request context already deactivated
                }
            }
        }
    }

    private static String resolveVehicleSuffix(Class<?> testClass) {
        String simpleName = testClass.getSimpleName();
        if (simpleName.endsWith("EjblitejsfTest")) {
            return "_from_ejblitejsf";
        }
        if (simpleName.endsWith("EjblitejspTest")) {
            return "_from_ejblitejsp";
        }
        if (simpleName.endsWith("Ejbliteservlet2Test")) {
            return "_from_ejbliteservlet2";
        }
        return "_from_ejbliteservlet";
    }

    private static RequestContextController resolveRequestContextController(BeanManager beanManager) {
        var beans = beanManager.getBeans(RequestContextController.class);
        if (beans.isEmpty()) {
            return null;
        }
        Bean<?> bean = beanManager.resolve(beans);
        return (RequestContextController) beanManager.getReference(
                bean, RequestContextController.class, beanManager.createCreationalContext(bean));
    }

    private static void invokeOptionalSetter(Object instance, String methodName, String value) {
        for (Class<?> c = instance.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Method method = c.getDeclaredMethod(methodName, String.class);
                method.setAccessible(true);
                method.invoke(instance, value);
                return;
            } catch (NoSuchMethodException ignored) {
                // Walk superclass chain
            } catch (Exception ex) {
                throw new IllegalStateException("Failed invoking " + methodName + " on TCK test client", ex);
            }
        }
    }

    private static void invokeOptionalSetup(Object instance, Properties setupProps) {
        for (Class<?> c = instance.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Method method = c.getDeclaredMethod("setup", String[].class, Properties.class);
                method.setAccessible(true);
                method.invoke(instance, new String[0], setupProps);
                return;
            } catch (NoSuchMethodException ignored) {
                // Walk superclass chain
            } catch (InvocationTargetException ex) {
                Throwable cause = ex.getCause();
                throw new IllegalStateException("TCK client setup failed", cause != null ? cause : ex);
            } catch (Exception ex) {
                throw new IllegalStateException("Failed invoking setup on TCK test client", ex);
            }
        }
    }

    private static void invokeOptionalCleanup(Object instance) {
        for (Class<?> c = instance.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Method method = c.getDeclaredMethod("cleanup");
                method.setAccessible(true);
                method.invoke(instance);
                return;
            } catch (NoSuchMethodException ignored) {
                // Best-effort cleanup
            } catch (Exception ignored) {
                // Best-effort cleanup
            }
        }
    }

    private static <X> InvocationHolder<X> prepareAndInject(ActiveDeployment deployment,
                                                            BeanManager beanManager,
                                                            X testInstance) {
        @SuppressWarnings("unchecked")
        Class<X> testClass = (Class<X>) testInstance.getClass();
        if (deployment.persistenceManager() != null) {
            deployment.persistenceManager().bindDataSourcesFromClass(testClass);
        }
        try {
            EjbInjectionTarget.bindClassLevelAnnotations(
                    testClass,
                    deployment.registry(),
                    beanManager,
                    deployment.namingProvider(),
                    deployment.transactionProvider()
            );
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to bind class-level @EJB/@Resource on " + testClass.getName(), ex);
        }
        AnnotatedType<X> annotatedType = beanManager.createAnnotatedType(testClass);
        InjectionTarget<X> delegate = beanManager.getInjectionTargetFactory(annotatedType).createInjectionTarget(null);
        EjbInjectionTarget<X> ejbTarget = new EjbInjectionTarget<>(
                delegate,
                testClass,
                deployment.registry(),
                beanManager,
                deployment.namingProvider(),
                deployment.transactionProvider()
        );
        CreationalContext<X> creationalContext = beanManager.createCreationalContext(null);
        ejbTarget.inject(testInstance, creationalContext);
        if (deployment.persistenceManager() != null) {
            deployment.persistenceManager().injectPersistence(testInstance);
        }
        try {
            ejbTarget.postConstruct(testInstance);
        } catch (RuntimeException ex) {
            invokeLifecycleReflectively(testInstance, PostConstruct.class);
        }
        return new InvocationHolder<>(ejbTarget, testInstance, creationalContext);
    }

    private static void invokeLifecycleReflectively(Object instance, Class<? extends Annotation> annotation) {
        List<Class<?>> hierarchy = new ArrayList<>();
        for (Class<?> c = instance.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            hierarchy.add(0, c);
        }
        for (Class<?> c : hierarchy) {
            for (Method m : c.getDeclaredMethods()) {
                if (m.isAnnotationPresent(annotation) && m.getParameterCount() == 0) {
                    try {
                        m.setAccessible(true);
                        m.invoke(instance);
                    } catch (InvocationTargetException ex) {
                        Throwable cause = ex.getCause();
                        throw new IllegalStateException(
                                "Lifecycle method failed: " + c.getName() + "." + m.getName(), cause);
                    } catch (IllegalAccessException ex) {
                        throw new IllegalStateException(
                                "Cannot access lifecycle method: " + c.getName() + "." + m.getName(), ex);
                    }
                }
            }
        }
    }

    private static final class InvocationHolder<X> {
        private final InjectionTarget<X> injectionTarget;
        private final X instance;
        private final CreationalContext<X> creationalContext;

        private InvocationHolder(InjectionTarget<X> injectionTarget,
                                 X instance,
                                 CreationalContext<X> creationalContext) {
            this.injectionTarget = injectionTarget;
            this.instance = instance;
            this.creationalContext = creationalContext;
        }

        private void dispose() {
            try {
                try {
                    injectionTarget.preDestroy(instance);
                } catch (RuntimeException ex) {
                    invokeLifecycleReflectively(instance, PreDestroy.class);
                }
            } finally {
                creationalContext.release();
            }
        }
    }
}
