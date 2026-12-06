package dev.thihup.caleb.tests;

import dev.thihup.caleb.core.cdi.EjbLiteExtension;
import dev.thihup.caleb.core.interceptor.EjbAsyncInterceptor;
import dev.thihup.caleb.core.interceptor.EjbConcurrencyInterceptor;
import dev.thihup.caleb.core.interceptor.EjbSecurityInterceptor;
import dev.thihup.caleb.core.interceptor.EjbStatefulInterceptor;
import dev.thihup.caleb.core.interceptor.EjbTransactionInterceptor;
import dev.thihup.caleb.core.interceptor.EjbXmlInterceptor;
import dev.thihup.caleb.core.provider.ThreadLocalSecurityContextProvider;
import jakarta.annotation.Resource;
import jakarta.annotation.security.DeclareRoles;
import jakarta.annotation.security.DenyAll;
import jakarta.annotation.security.PermitAll;
import jakarta.annotation.security.RolesAllowed;
import jakarta.annotation.security.RunAs;
import jakarta.ejb.EJB;
import jakarta.ejb.EJBAccessException;
import jakarta.ejb.SessionContext;
import jakarta.ejb.Singleton;
import jakarta.ejb.Stateless;
import jakarta.ejb.Timer;
import jakarta.ejb.TimerConfig;
import jakarta.ejb.TimerService;
import jakarta.ejb.Timeout;
import jakarta.enterprise.inject.se.SeContainer;
import jakarta.enterprise.inject.se.SeContainerInitializer;
import jakarta.enterprise.inject.spi.DefinitionException;
import jakarta.interceptor.AroundTimeout;
import jakarta.interceptor.ExcludeClassInterceptors;
import jakarta.interceptor.Interceptors;
import jakarta.interceptor.InvocationContext;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SecurityAndInterceptorsTest {

    @Stateless
    @DeclareRoles({"ADMIN", "AUDITOR", "WORKER"})
    @RolesAllowed("USER")
    public static class SecuredBean {

        @Resource
        private SessionContext sessionContext;

        public String userOnly() {
            return "user:" + sessionContext.getCallerPrincipal().getName();
        }

        @RolesAllowed("ADMIN")
        public String adminOnly() {
            return "admin:" + sessionContext.getCallerPrincipal().getName();
        }

        @PermitAll
        public String openForAll() {
            return "open:" + sessionContext.isCallerInRole("ADMIN");
        }

        @DenyAll
        public String blockedForever() {
            return "unreachable";
        }
    }

    @Stateless
    @RolesAllowed("DISPATCHER")
    @RunAs("INTERNAL_WORKER")
    public static class RunAsRelayBean {

        @EJB
        private DownstreamWorkerBean downstream;

        public String relayWork() {
            return downstream.executeAsInternalWorker();
        }
    }

    @Stateless
    @RolesAllowed("INTERNAL_WORKER")
    public static class DownstreamWorkerBean {

        @Resource
        private SessionContext sessionContext;

        public String executeAsInternalWorker() {
            return "worker:" + sessionContext.getCallerPrincipal().getName()
                    + ":" + sessionContext.isCallerInRole("INTERNAL_WORKER");
        }
    }

    public static class ExternalTimeoutAuditInterceptor {
        @AroundTimeout
        public Object onTimeout(InvocationContext ctx) throws Exception {
            @SuppressWarnings("unchecked")
            List<String> trace = (List<String>) ctx.getContextData().computeIfAbsent("trace", k -> new CopyOnWriteArrayList<String>());
            trace.add("external:" + ((Timer) ctx.getTimer()).getInfo());
            ctx.getContextData().put("auditedBy", "ExternalTimeoutAuditInterceptor");
            return ctx.proceed();
        }
    }

    @Singleton
    @Interceptors(ExternalTimeoutAuditInterceptor.class)
    public static class TimedBeanWithAroundTimeout {

        @Resource
        private TimerService timerService;

        @Resource
        private SessionContext sessionContext;

        private final List<String> trace = new CopyOnWriteArrayList<>();
        private final CountDownLatch latch = new CountDownLatch(1);
        private volatile String observedAudit;

        public void fireOnce() {
            timerService.createSingleActionTimer(30L, new TimerConfig("audit-info", false));
        }

        @AroundTimeout
        Object beanAroundTimeout(InvocationContext ctx) throws Exception {
            trace.add("bean-around-timeout:" + ((Timer) ctx.getTimer()).getInfo());
            return ctx.proceed();
        }

        @Timeout
        void handleTimeout(Timer timer) {
            @SuppressWarnings("unchecked")
            List<String> interceptorTrace = (List<String>) sessionContext.getContextData().get("trace");
            if (interceptorTrace != null) {
                trace.addAll(0, interceptorTrace);
            }
            observedAudit = (String) sessionContext.getContextData().get("auditedBy");
            trace.add("timeout:" + timer.getInfo());
            latch.countDown();
        }

        public CountDownLatch getLatch() {
            return latch;
        }

        public List<String> getTrace() {
            return List.copyOf(trace);
        }

        public String getObservedAudit() {
            return observedAudit;
        }
    }

    @Singleton
    @Interceptors(ExternalTimeoutAuditInterceptor.class)
    public static class ExcludeClassAroundTimeoutBean {

        @Resource
        private TimerService timerService;

        @Resource
        private SessionContext sessionContext;

        private final CountDownLatch latch = new CountDownLatch(1);
        private volatile Object auditedBy = "unset";

        public void fireOnce() {
            timerService.createSingleActionTimer(30L, new TimerConfig("excluded", false));
        }

        @Timeout
        @ExcludeClassInterceptors
        void handleTimeout(Timer timer) {
            auditedBy = sessionContext.getContextData().get("auditedBy");
            latch.countDown();
        }

        public CountDownLatch getLatch() {
            return latch;
        }

        public Object getAuditedBy() {
            return auditedBy;
        }
    }

    @Stateless
    public static class ConflictingSecurityBean {
        @PermitAll
        @DenyAll
        public void invalid() {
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
                .addExtensions(new EjbLiteExtension())
                .addBeanClasses(all)
                .initialize();
    }

    @Test
    void rolesAllowedPermitAllDenyAllAndRunAsAreEnforced() {
        try (SeContainer container = newContainer(
                SecuredBean.class,
                RunAsRelayBean.class,
                DownstreamWorkerBean.class)) {
            SecuredBean secured = container.select(SecuredBean.class).get();
            RunAsRelayBean relay = container.select(RunAsRelayBean.class).get();
            DownstreamWorkerBean downstream = container.select(DownstreamWorkerBean.class).get();

            // Anonymous caller: PermitAll passes, RolesAllowed & DenyAll fail
            assertEquals("open:false", secured.openForAll());
            assertThrows(EJBAccessException.class, secured::userOnly);
            assertThrows(EJBAccessException.class, secured::adminOnly);
            assertThrows(EJBAccessException.class, secured::blockedForever);

            // USER role: userOnly passes, adminOnly fails
            ThreadLocalSecurityContextProvider.setIdentity(() -> "bob", Set.of("USER"));
            try {
                assertEquals("user:bob", secured.userOnly());
                assertThrows(EJBAccessException.class, secured::adminOnly);
                assertThrows(EJBAccessException.class, secured::blockedForever);
            } finally {
                ThreadLocalSecurityContextProvider.clearIdentity();
            }

            // ADMIN role: adminOnly & openForAll pass, DenyAll still throws EJBAccessException
            ThreadLocalSecurityContextProvider.setIdentity(() -> "alice", Set.of("ADMIN"));
            try {
                assertEquals("admin:alice", secured.adminOnly());
                assertEquals("open:true", secured.openForAll());
                assertThrows(EJBAccessException.class, secured::blockedForever);
            } finally {
                ThreadLocalSecurityContextProvider.clearIdentity();
            }

            // @RunAs switches identity cleanly for downstream bean and restores caller afterwards
            ThreadLocalSecurityContextProvider.setIdentity(() -> "dispatcher", Set.of("DISPATCHER"));
            try {
                assertThrows(EJBAccessException.class, downstream::executeAsInternalWorker);
                assertEquals("worker:INTERNAL_WORKER:true", relay.relayWork());
                // Caller identity restored cleanly after relayWork() returns
                assertThrows(EJBAccessException.class, downstream::executeAsInternalWorker);
            } finally {
                ThreadLocalSecurityContextProvider.clearIdentity();
            }
        }
    }

    @Test
    void aroundTimeoutAndExcludeClassInterceptorsWorkWithTimerCallbacks() throws Exception {
        try (SeContainer container = newContainer(
                TimedBeanWithAroundTimeout.class,
                ExcludeClassAroundTimeoutBean.class,
                ExternalTimeoutAuditInterceptor.class)) {
            TimedBeanWithAroundTimeout timed = container.select(TimedBeanWithAroundTimeout.class).get();
            ExcludeClassAroundTimeoutBean excluded = container.select(ExcludeClassAroundTimeoutBean.class).get();

            timed.fireOnce();
            assertTrue(timed.getLatch().await(5, TimeUnit.SECONDS));
            assertEquals(List.of(
                    "external:audit-info",
                    "bean-around-timeout:audit-info",
                    "timeout:audit-info"
            ), timed.getTrace());
            assertEquals("ExternalTimeoutAuditInterceptor", timed.getObservedAudit());

            excluded.fireOnce();
            assertTrue(excluded.getLatch().await(5, TimeUnit.SECONDS));
            assertFalse("ExternalTimeoutAuditInterceptor".equals(excluded.getAuditedBy()));
        }
    }

    @Test
    void conflictingSecurityAnnotationsFailDeployment() {
        assertThrows(DefinitionException.class, () -> {
            try (SeContainer container = newContainer(ConflictingSecurityBean.class)) {
                assertTrue(container.isRunning());
            }
        });
    }
}
