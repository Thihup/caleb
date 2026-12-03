package dev.thihup.ejb.tck.arquillian;

import dev.thihup.ejb.core.cdi.EjbInjectionTarget;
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

import java.lang.reflect.Method;

/**
 * In-JVM Arquillian {@link Protocol} registered under {@code "javatest"} so official EJB TCK
 * {@code @OverProtocol("javatest")} tests execute directly inside the deployed Weld SE / EJB Lite container.
 */
public class JakartaBeansLiteProtocol implements Protocol<JakartaBeansLiteProtocolConfiguration> {

    public JakartaBeansLiteProtocol() {
    }

    @Override
    public Class<JakartaBeansLiteProtocolConfiguration> getProtocolConfigurationClass() {
        return JakartaBeansLiteProtocolConfiguration.class;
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
    public ContainerMethodExecutor getExecutor(JakartaBeansLiteProtocolConfiguration protocolConfiguration,
                                               ProtocolMetaData metaData,
                                               CommandCallback callback) {
        return JakartaBeansLiteProtocol::executeTestMethod;
    }

    private static TestResult executeTestMethod(TestMethodExecutor testMethodExecutor) {
        ActiveDeployment deployment = ActiveDeployment.get();
        if (deployment == null) {
            return TestResult.failed(new IllegalStateException("No active Jakarta Beans Lite deployment"));
        }

        BeanManager beanManager = deployment.beanManager();
        RequestContextController requestContext = resolveRequestContextController(beanManager);
        boolean activated = requestContext != null && requestContext.activate();

        Object testInstance = testMethodExecutor.getInstance();
        InvocationHolder<?> lifecycle = null;
        try {
            if (testInstance != null) {
                invokeOptionalSetter(testInstance, "setModuleName", deployment.moduleName());
                lifecycle = prepareAndInject(deployment, beanManager, testInstance);
            }
            testMethodExecutor.invoke();
            return TestResult.passed();
        } catch (Throwable ex) {
            return TestResult.failed(ex);
        } finally {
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

    private static <X> InvocationHolder<X> prepareAndInject(ActiveDeployment deployment,
                                                            BeanManager beanManager,
                                                            X testInstance) {
        @SuppressWarnings("unchecked")
        Class<X> testClass = (Class<X>) testInstance.getClass();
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
        ejbTarget.postConstruct(testInstance);
        return new InvocationHolder<>(ejbTarget, testInstance, creationalContext);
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
                injectionTarget.preDestroy(instance);
            } finally {
                creationalContext.release();
            }
        }
    }
}
