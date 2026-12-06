package dev.thihup.caleb.tests;

import dev.thihup.caleb.core.cdi.EjbLiteExtension;
import dev.thihup.caleb.core.interceptor.EjbConcurrencyInterceptor;
import dev.thihup.caleb.core.interceptor.EjbStatefulInterceptor;
import dev.thihup.caleb.spi.NamingProvider;
import jakarta.annotation.Resource;
import jakarta.ejb.EJB;
import jakarta.ejb.EJBContext;
import jakarta.ejb.EJBException;
import jakarta.ejb.Local;
import jakarta.ejb.LocalBean;
import jakarta.ejb.Remote;
import jakarta.ejb.SessionContext;
import jakarta.ejb.Stateful;
import jakarta.ejb.Stateless;
import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.inject.se.SeContainer;
import jakarta.enterprise.inject.se.SeContainerInitializer;
import jakarta.enterprise.inject.spi.DefinitionException;
import jakarta.transaction.UserTransaction;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ViewsInjectionAndJndiTest {

    public interface PaymentGateway {
        String charge(int cents);

        Class<?> invokedInterface();
    }

    public interface UnusedInterface {
        void noop();
    }

    @Local
    public interface AuditService {
        String log(String event);
    }

    @Stateless(name = "StripeGateway")
    @Local(PaymentGateway.class)
    @LocalBean
    public static class StripeGatewayBean implements PaymentGateway {

        @Resource
        SessionContext sessionContext;

        @Override
        public String charge(int cents) {
            return "stripe:" + cents;
        }

        @Override
        public Class<?> invokedInterface() {
            return sessionContext.getInvokedBusinessInterface();
        }

        public String directOnlyMethod() {
            return "no-interface:" + sessionContext.getInvokedBusinessInterface().getSimpleName();
        }

        public String selfInvokeThroughLocalView(int cents) {
            return sessionContext.getBusinessObject(PaymentGateway.class).charge(cents);
        }

        public AuditService invalidViewLookup() {
            return sessionContext.getBusinessObject(AuditService.class);
        }
    }

    @Stateless(name = "PayPalGateway")
    @Local(PaymentGateway.class)
    public static class PayPalGatewayBean implements PaymentGateway {

        @Override
        public String charge(int cents) {
            return "paypal:" + cents;
        }

        @Override
        public Class<?> invokedInterface() {
            return PaymentGateway.class;
        }
    }

    @Stateless
    public static class DefaultAuditBean implements AuditService {
        @Override
        public String log(String event) {
            return "audit:" + event;
        }
    }

    @Stateful(name = "SessionCounter")
    public static class SessionCounterBean {
        private int count;

        public int increment() {
            return ++count;
        }
    }

    @Dependent
    public static class ClientFacade {
        @EJB(beanName = "StripeGateway")
        PaymentGateway stripeViaField;

        private PaymentGateway paypalViaSetter;
        private AuditService auditService;
        private StripeGatewayBean noInterfaceView;
        private PaymentGateway jndiLookupView;

        @Resource
        SessionContext sessionContext;

        @Resource
        EJBContext ejbContext;

        @Resource
        UserTransaction userTransaction;

        @Resource(name = "app/greeting")
        String greeting;

        @EJB(beanName = "PayPalGateway")
        void setPaypalViaSetter(PaymentGateway paypalViaSetter) {
            this.paypalViaSetter = paypalViaSetter;
        }

        @EJB
        void setAuditService(AuditService auditService) {
            this.auditService = auditService;
        }

        @EJB
        void setNoInterfaceView(StripeGatewayBean noInterfaceView) {
            this.noInterfaceView = noInterfaceView;
        }

        @EJB(lookup = "java:module/StripeGateway!dev.thihup.caleb.tests.ViewsInjectionAndJndiTest$PaymentGateway")
        void setJndiLookupView(PaymentGateway jndiLookupView) {
            this.jndiLookupView = jndiLookupView;
        }
    }

    @Dependent
    public static class AmbiguousClient {
        @EJB
        PaymentGateway ambiguousGateway;
    }

    @Remote
    @Stateless
    public static class ForbiddenRemoteBean {
    }

    @Stateless
    @Local(UnusedInterface.class)
    public static class InvalidLocalInterfaceBean {
    }

    private static SeContainer newContainer(Class<?>... classes) {
        Class<?>[] all = new Class<?>[classes.length + 2];
        all[0] = EjbConcurrencyInterceptor.class;
        all[1] = EjbStatefulInterceptor.class;
        System.arraycopy(classes, 0, all, 2, classes.length);
        return SeContainerInitializer.newInstance()
                .disableDiscovery()
                .addExtensions(new EjbLiteExtension())
                .addBeanClasses(all)
                .initialize();
    }

    @Test
    void multiViewInjectionAndInvokedBusinessInterfaceWork() throws Exception {
        try (SeContainer container = newContainer(
                StripeGatewayBean.class,
                PayPalGatewayBean.class,
                DefaultAuditBean.class,
                SessionCounterBean.class,
                ClientFacade.class)) {

            NamingProvider naming = container.select(NamingProvider.class).get();
            naming.bind("java:comp/env/app/greeting", "Hello JNDI");

            ClientFacade client = container.select(ClientFacade.class).get();
            assertEquals("stripe:500", client.stripeViaField.charge(500));
            assertEquals(PaymentGateway.class, client.stripeViaField.invokedInterface());

            assertEquals("paypal:900", client.paypalViaSetter.charge(900));
            assertEquals("audit:boot", client.auditService.log("boot"));
            assertEquals("no-interface:StripeGatewayBean", client.noInterfaceView.directOnlyMethod());
            assertEquals("stripe:1200", client.noInterfaceView.selfInvokeThroughLocalView(1200));
            assertEquals("stripe:777", client.jndiLookupView.charge(777));

            assertThrows(IllegalStateException.class, client.noInterfaceView::invalidViewLookup);

            assertNotNull(client.sessionContext);
            assertNotNull(client.ejbContext);
            assertNotNull(client.userTransaction);
            assertEquals("Hello JNDI", client.greeting);
        }
    }

    @Test
    void portableJndiBindingsResolveStatelessAndFreshStatefulInstances() throws Exception {
        try (SeContainer container = newContainer(
                StripeGatewayBean.class,
                PayPalGatewayBean.class,
                DefaultAuditBean.class,
                SessionCounterBean.class,
                ClientFacade.class)) {

            container.select(NamingProvider.class).get().bind("java:comp/env/app/greeting", "Hello JNDI");
            ClientFacade client = container.select(ClientFacade.class).get();

            PaymentGateway globalGw = (PaymentGateway) client.sessionContext.lookup(
                    "java:global/default/StripeGateway!dev.thihup.caleb.tests.ViewsInjectionAndJndiTest$PaymentGateway");
            AuditService appAudit = (AuditService) client.sessionContext.lookup(
                    "java:app/default/DefaultAuditBean");
            AuditService moduleAudit = (AuditService) client.sessionContext.lookup(
                    "java:module/DefaultAuditBean!dev.thihup.caleb.tests.ViewsInjectionAndJndiTest$AuditService");

            assertEquals("stripe:100", globalGw.charge(100));
            assertEquals("audit:app", appAudit.log("app"));
            assertEquals("audit:mod", moduleAudit.log("mod"));
            assertNotNull(client.sessionContext.lookup("java:comp/EJBContext"));

            SessionCounterBean c1 = (SessionCounterBean) client.sessionContext.lookup("java:module/SessionCounter");
            SessionCounterBean c2 = (SessionCounterBean) client.sessionContext.lookup("java:module/SessionCounter");
            assertNotSame(c1, c2);
            assertEquals(1, c1.increment());
            assertEquals(2, c1.increment());
            assertEquals(1, c2.increment());
        }
    }

    @Test
    void ambiguousEjbInjectionFailsWithEjbException() {
        try (SeContainer container = newContainer(
                StripeGatewayBean.class,
                PayPalGatewayBean.class,
                AmbiguousClient.class)) {

            assertThrows(EJBException.class, () -> container.select(AmbiguousClient.class).get());
        }
    }

    @Test
    void remoteViewFailsLiteDeployment() {
        assertThrows(DefinitionException.class, () -> {
            try (SeContainer container = newContainer(ForbiddenRemoteBean.class)) {
                assertTrue(container.isRunning());
            }
        });
    }

    @Test
    void invalidLocalInterfaceFailsDeployment() {
        assertThrows(DefinitionException.class, () -> {
            try (SeContainer container = newContainer(InvalidLocalInterfaceBean.class)) {
                assertTrue(container.isRunning());
            }
        });
    }
}
