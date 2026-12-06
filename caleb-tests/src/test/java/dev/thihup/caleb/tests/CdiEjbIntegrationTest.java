package dev.thihup.caleb.tests;

import dev.thihup.caleb.core.cdi.EjbLiteExtension;
import dev.thihup.caleb.core.descriptor.EjbJarDescriptor;
import dev.thihup.caleb.core.interceptor.EjbAsyncInterceptor;
import dev.thihup.caleb.core.interceptor.EjbConcurrencyInterceptor;
import dev.thihup.caleb.core.interceptor.EjbSecurityInterceptor;
import dev.thihup.caleb.core.interceptor.EjbStatefulInterceptor;
import dev.thihup.caleb.core.interceptor.EjbTransactionInterceptor;
import dev.thihup.caleb.core.interceptor.EjbXmlInterceptor;
import jakarta.annotation.Resource;
import jakarta.ejb.EJB;
import jakarta.ejb.Local;
import jakarta.ejb.Remove;
import jakarta.ejb.SessionContext;
import jakarta.ejb.Stateful;
import jakarta.ejb.Stateless;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.inject.Produces;
import jakarta.enterprise.inject.Specializes;
import jakarta.enterprise.inject.se.SeContainer;
import jakarta.enterprise.inject.se.SeContainerInitializer;
import jakarta.enterprise.inject.spi.DefinitionException;
import jakarta.inject.Inject;
import jakarta.interceptor.AroundInvoke;
import jakarta.interceptor.Interceptors;
import jakarta.interceptor.InvocationContext;
import jakarta.transaction.Status;
import jakarta.transaction.TransactionSynchronizationRegistry;
import org.junit.jupiter.api.Test;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Cross-container (Weld module-path, Weld class-path, and OpenWebBeans) regression tests
 * for CDI 4.0 <-> Jakarta Enterprise Beans 4.0 Lite integration rules.
 */
class CdiEjbIntegrationTest {

    @Stateless
    public static class TsrBean {
        @Resource
        TransactionSynchronizationRegistry tsr;

        public int activeStatus() {
            assertNotNull(tsr);
            return tsr.getTransactionStatus();
        }
    }

    @Stateless
    public static class HelperEjb {
        public String ping() {
            return "pong";
        }
    }

    @Stateless
    public static class OrderingBean {
        final List<String> events = new ArrayList<>();

        @Resource
        SessionContext ctx;

        @EJB
        HelperEjb helper;

        @Inject
        void initCdi() {
            events.add("ctx=" + (ctx != null) + ",helper=" + (helper != null));
        }

        public List<String> getEvents() {
            return events;
        }
    }

    @Dependent
    public static class InjectedCollaborator {
        public String tag() {
            return "cdi-injected";
        }
    }

    public static class CdiAwareEjbInterceptor {
        @Inject
        InjectedCollaborator collaborator;

        @AroundInvoke
        public Object intercept(InvocationContext ctx) throws Exception {
            String prefix = collaborator != null ? collaborator.tag() : "missing";
            return prefix + ":" + ctx.proceed();
        }
    }

    @Stateless
    @Interceptors(CdiAwareEjbInterceptor.class)
    public static class InterceptedByCdiAwareEjb {
        public String work() {
            return "ok";
        }
    }

    @Stateful
    @ApplicationScoped
    public static class NormalScopedStatefulBean implements Serializable {
        private static final long serialVersionUID = 1L;

        public String hello() {
            return "alive";
        }

        @Remove
        public void destroyManually() {
            // Forbidden by CDI 4.0 §3.2.1 on non-@Dependent @Stateful beans
        }
    }

    @Local
    public interface GreetingService {
        String greet();
    }

    @Stateless
    public static class BaseGreetingBean implements GreetingService {
        @Override
        public String greet() {
            return "base";
        }
    }

    @Stateless
    @Specializes
    public static class SpecializedGreetingBean extends BaseGreetingBean implements GreetingService {
        @Override
        public String greet() {
            return "specialized";
        }
    }

    @Stateless
    public static class BrokenNonStaticProducerFieldBean {
        @Produces
        String illegal = "nope";
    }

    @Local
    public interface OnlyAllowedView {
        String allowed();
    }

    @Stateless
    public static class BrokenNonBusinessProducerMethodBean implements OnlyAllowedView {
        @Override
        public String allowed() {
            return "ok";
        }

        @Produces
        public String notOnLocalInterface() {
            return "illegal";
        }
    }

    private static SeContainer newContainer(Class<?>... classes) {
        Class<?>[] all = new Class<?>[classes.length + 6];
        all[0] = EjbAsyncInterceptor.class;
        all[1] = EjbSecurityInterceptor.class;
        all[2] = EjbConcurrencyInterceptor.class;
        all[3] = EjbTransactionInterceptor.class;
        all[4] = EjbStatefulInterceptor.class;
        all[5] = EjbXmlInterceptor.class;
        System.arraycopy(classes, 0, all, 6, classes.length);
        return SeContainerInitializer.newInstance()
                .disableDiscovery()
                .addExtensions(new EjbLiteExtension(EjbJarDescriptor.EMPTY))
                .addBeanClasses(all)
                .initialize();
    }

    @Test
    void resourceTransactionSynchronizationRegistryIsInjected() {
        try (SeContainer container = newContainer(TsrBean.class)) {
            TsrBean bean = container.select(TsrBean.class).get();
            assertEquals(Status.STATUS_ACTIVE, bean.activeStatus());
        }
    }

    @Test
    void ejbAndResourceInjectionHappensBeforeCdiInitializer() {
        try (SeContainer container = newContainer(HelperEjb.class, OrderingBean.class)) {
            OrderingBean bean = container.select(OrderingBean.class).get();
            assertEquals(List.of("ctx=true,helper=true"), bean.getEvents());
        }
    }

    @Test
    void cdiInjectionWorksInsideEjbInterceptors() {
        try (SeContainer container = newContainer(
                InjectedCollaborator.class,
                CdiAwareEjbInterceptor.class,
                InterceptedByCdiAwareEjb.class)) {
            InterceptedByCdiAwareEjb bean = container.select(InterceptedByCdiAwareEjb.class).get();
            assertEquals("cdi-injected:ok", bean.work());
        }
    }

    @Test
    void callingRemoveOnNormalScopedStatefulBeanThrowsUnsupportedOperationException() {
        try (SeContainer container = newContainer(NormalScopedStatefulBean.class)) {
            NormalScopedStatefulBean bean = container.select(NormalScopedStatefulBean.class).get();
            assertEquals("alive", bean.hello());
            assertThrows(UnsupportedOperationException.class, bean::destroyManually);
        }
    }

    @Test
    void specializingSessionBeanOverridesSuperclassWithoutDuplicateQualifiers() {
        try (SeContainer container = newContainer(BaseGreetingBean.class, SpecializedGreetingBean.class)) {
            GreetingService service = container.select(GreetingService.class).get();
            assertEquals("specialized", service.greet());
        }
    }

    @Test
    void nonStaticProducerFieldOnSessionBeanFailsDeployment() {
        Throwable ex = assertThrows(Throwable.class, () -> newContainer(BrokenNonStaticProducerFieldBean.class));
        assertTrue(hasCause(ex, DefinitionException.class), () -> "Expected DefinitionException, got: " + ex);
    }

    @Test
    void nonBusinessProducerMethodOnSessionBeanFailsDeployment() {
        Throwable ex = assertThrows(Throwable.class, () -> newContainer(BrokenNonBusinessProducerMethodBean.class));
        assertTrue(hasCause(ex, DefinitionException.class), () -> "Expected DefinitionException, got: " + ex);
    }

    private static boolean hasCause(Throwable ex, Class<? extends Throwable> type) {
        for (Throwable cur = ex; cur != null; cur = cur.getCause()) {
            if (type.isInstance(cur)) {
                return true;
            }
        }
        return false;
    }
}
