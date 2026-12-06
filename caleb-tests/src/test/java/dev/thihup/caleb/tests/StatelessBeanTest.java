package dev.thihup.caleb.tests;

import dev.thihup.caleb.core.cdi.EjbLiteExtension;
import dev.thihup.caleb.core.interceptor.EjbConcurrencyInterceptor;
import dev.thihup.caleb.core.provider.ThreadLocalSecurityContextProvider;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.ejb.SessionContext;
import jakarta.ejb.Stateless;
import jakarta.enterprise.inject.se.SeContainer;
import jakarta.enterprise.inject.se.SeContainerInitializer;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StatelessBeanTest {

    private static final AtomicInteger CONSTRUCTED = new AtomicInteger();
    private static final AtomicInteger DESTROYED = new AtomicInteger();

    @Stateless
    public static class GreeterService {

        @Inject
        SessionContext sessionContext;

        @PostConstruct
        void init() {
            CONSTRUCTED.incrementAndGet();
        }

        @PreDestroy
        void destroy() {
            DESTROYED.incrementAndGet();
        }

        public String greet() {
            return "Hello, " + sessionContext.getCallerPrincipal().getName()
                    + " (admin=" + sessionContext.isCallerInRole("ADMIN") + ")";
        }

        public Class<?> invokedInterface() {
            return sessionContext.getInvokedBusinessInterface();
        }

        public String delegateViaBusinessObject() {
            return sessionContext.getBusinessObject(GreeterService.class).internalMessage();
        }

        public String internalMessage() {
            return "self-ok";
        }

        public boolean checkRollbackOnlyOutsideTx() {
            return sessionContext.getRollbackOnly();
        }
    }

    @Test
    void statelessLifecycleInjectionAndSessionContextWork() {
        CONSTRUCTED.set(0);
        DESTROYED.set(0);

        try (SeContainer container = SeContainerInitializer.newInstance()
                .disableDiscovery()
                .addExtensions(new EjbLiteExtension())
                .addBeanClasses(EjbConcurrencyInterceptor.class, GreeterService.class)
                .initialize()) {

            GreeterService service = container.select(GreeterService.class).get();
            assertEquals("Hello, ANONYMOUS (admin=false)", service.greet());
            assertEquals(GreeterService.class, service.invokedInterface());
            assertEquals("self-ok", service.delegateViaBusinessObject());
            assertThrows(IllegalStateException.class, service::checkRollbackOnlyOutsideTx);

            ThreadLocalSecurityContextProvider.setIdentity(() -> "thiago", Set.of("ADMIN", "USER"));
            try {
                assertEquals("Hello, thiago (admin=true)", service.greet());
            } finally {
                ThreadLocalSecurityContextProvider.clearIdentity();
            }

            assertFalse(CONSTRUCTED.get() == 0);
        }

        assertTrue(DESTROYED.get() >= 1);
    }
}
