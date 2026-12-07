package dev.thihup.caleb.tck.arquillian;

import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.inject.spi.AfterBeanDiscovery;
import jakarta.enterprise.inject.spi.InjectionPoint;
import jakarta.enterprise.util.AnnotationLiteral;
import jakarta.faces.annotation.ManagedProperty;

import java.lang.annotation.Annotation;

/**
 * Registers a synthetic CDI bean satisfying Jakarta Faces {@code @Inject @ManagedProperty} fields
 * on TCK {@code EJBLiteJsfClientBase} test clients without requiring a full Faces runtime.
 */
final class TckManagedPropertyProducer {

    private static final ThreadLocal<String> CURRENT_TEST_NAME = new ThreadLocal<>();

    private TckManagedPropertyProducer() {
    }

    static void setCurrentTestName(String testName) {
        if (testName == null) {
            CURRENT_TEST_NAME.remove();
        } else {
            CURRENT_TEST_NAME.set(testName);
        }
    }

    static void clearCurrentTestName() {
        CURRENT_TEST_NAME.remove();
    }

    static void registerBean(AfterBeanDiscovery abd) {
        abd.<String>addBean()
                .beanClass(TckManagedPropertyProducer.class)
                .types(String.class, Object.class)
                .qualifiers(new ManagedPropertyLiteral(""))
                .scope(Dependent.class)
                .produceWith(instance -> {
                    InjectionPoint ip = instance.select(InjectionPoint.class).get();
                    return produceManagedProperty(ip);
                });
    }

    private static String produceManagedProperty(InjectionPoint injectionPoint) {
        String expression = extractExpression(injectionPoint);
        if (expression != null && expression.contains("requestContextPath")) {
            ActiveDeployment deployment = ActiveDeployment.get();
            return deployment != null && deployment.moduleName() != null
                    ? "/" + deployment.moduleName()
                    : "";
        }
        if (expression != null && expression.contains("testName")) {
            String testName = CURRENT_TEST_NAME.get();
            return testName != null ? testName : "";
        }
        return "";
    }

    private static String extractExpression(InjectionPoint injectionPoint) {
        if (injectionPoint == null) {
            return null;
        }
        for (Annotation qualifier : injectionPoint.getQualifiers()) {
            if (qualifier instanceof ManagedProperty mp) {
                return mp.value();
            }
        }
        return null;
    }

    @SuppressWarnings("all")
    private static final class ManagedPropertyLiteral extends AnnotationLiteral<ManagedProperty> implements ManagedProperty {
        private static final long serialVersionUID = 1L;
        private final String value;

        private ManagedPropertyLiteral(String value) {
            this.value = value;
        }

        @Override
        public String value() {
            return value;
        }
    }
}
