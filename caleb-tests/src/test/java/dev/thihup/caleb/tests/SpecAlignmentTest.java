package dev.thihup.caleb.tests;

import dev.thihup.caleb.core.cdi.EjbLiteExtension;
import dev.thihup.caleb.core.descriptor.EjbJarDescriptor;
import dev.thihup.caleb.core.descriptor.EjbJarXmlParser;
import dev.thihup.caleb.core.interceptor.EjbAsyncInterceptor;
import dev.thihup.caleb.core.interceptor.EjbConcurrencyInterceptor;
import dev.thihup.caleb.core.interceptor.EjbSecurityInterceptor;
import dev.thihup.caleb.core.interceptor.EjbStatefulInterceptor;
import dev.thihup.caleb.core.interceptor.EjbStatelessPoolInterceptor;
import dev.thihup.caleb.core.interceptor.EjbTransactionInterceptor;
import dev.thihup.caleb.core.interceptor.EjbXmlInterceptor;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.annotation.Resource;
import jakarta.ejb.AsyncResult;
import jakarta.ejb.Asynchronous;
import jakarta.ejb.DependsOn;
import jakarta.ejb.EJB;
import jakarta.ejb.IllegalLoopbackException;
import jakarta.ejb.Local;
import jakarta.ejb.Lock;
import jakarta.ejb.LockType;
import jakarta.ejb.NoSuchEJBException;
import jakarta.ejb.SessionContext;
import jakarta.ejb.Singleton;
import jakarta.ejb.Startup;
import jakarta.ejb.Stateful;
import jakarta.ejb.StatefulTimeout;
import jakarta.ejb.Stateless;
import jakarta.enterprise.inject.se.SeContainer;
import jakarta.enterprise.inject.se.SeContainerInitializer;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies Jakarta Enterprise Beans 4.0 Core Spec alignment improvements:
 * <ul>
 *   <li>§4.8.5.5: {@link IllegalLoopbackException} on {@code @Lock(READ)} -> {@code @Lock(WRITE)} upgrade</li>
 *   <li>§4.5: {@code getInvokedBusinessInterface()} propagation in {@code @Asynchronous} calls</li>
 *   <li>§4.8.1: Reverse {@code @PreDestroy} ordering for {@code @Singleton} {@code @DependsOn}</li>
 *   <li>§4.3.11: Background eviction of expired {@code @StatefulTimeout} instances</li>
 *   <li>§16.2.2: Per-bean {@code java:comp/env} isolation</li>
 *   <li>§4.7.2: {@code SessionContext} restrictions inside {@code @Stateless} {@code @PostConstruct}</li>
 * </ul>
 */
class SpecAlignmentTest {

    // --- 1. IllegalLoopbackException (§4.8.5.5) ---

    @Singleton
    public static class LoopbackSingleton {

        @Resource
        SessionContext ctx;

        @Lock(LockType.READ)
        public String readCallingWrite() {
            LoopbackSingleton self = ctx.getBusinessObject(LoopbackSingleton.class);
            return self.writeMethod();
        }

        @Lock(LockType.WRITE)
        public String writeCallingRead() {
            LoopbackSingleton self = ctx.getBusinessObject(LoopbackSingleton.class);
            return self.readMethod();
        }

        @Lock(LockType.WRITE)
        public String writeMethod() {
            return "write-ok";
        }

        @Lock(LockType.READ)
        public String readMethod() {
            return "read-ok";
        }
    }

    // --- 2. Async invokedBusinessInterface propagation (§4.5) ---

    @Local
    public interface AsyncView {
        Future<Class<?>> fetchInvokedView();
    }

    @Stateless
    public static class AsyncViewBean implements AsyncView {

        @Resource
        SessionContext ctx;

        @Override
        @Asynchronous
        public Future<Class<?>> fetchInvokedView() {
            return new AsyncResult<>(ctx.getInvokedBusinessInterface());
        }
    }

    @Stateless
    public static class AsyncViewCaller {

        @EJB
        AsyncView asyncView;

        public Future<Class<?>> callViaLocalInterface() {
            return asyncView.fetchInvokedView();
        }
    }

    // --- 3. Reverse @PreDestroy for @DependsOn (§4.8.1) ---

    static final List<String> SINGLETON_LIFECYCLE = new CopyOnWriteArrayList<>();

    @Singleton(name = "BaseSingleton")
    @Startup
    public static class BaseSingleton {

        @PostConstruct
        void init() {
            SINGLETON_LIFECYCLE.add("init:Base");
        }

        @PreDestroy
        void destroy() {
            SINGLETON_LIFECYCLE.add("destroy:Base");
        }
    }

    @Singleton(name = "DependentSingleton")
    @Startup
    @DependsOn("BaseSingleton")
    public static class DependentSingleton {

        @PostConstruct
        void init() {
            SINGLETON_LIFECYCLE.add("init:Dependent");
        }

        @PreDestroy
        void destroy() {
            SINGLETON_LIFECYCLE.add("destroy:Dependent");
        }
    }

    // --- 4. Active background eviction for @StatefulTimeout (§4.3.11) ---

    @Stateful
    @StatefulTimeout(value = 150, unit = TimeUnit.MILLISECONDS)
    public static class ExpiringStatefulBean {

        static volatile CountDownLatch preDestroyLatch;

        public String ping() {
            return "pong";
        }

        @PreDestroy
        void onDestroy() {
            CountDownLatch latch = preDestroyLatch;
            if (latch != null) {
                latch.countDown();
            }
        }
    }

    // --- 5. Per-bean java:comp/env isolation (§16.2.2) ---

    @Stateless(name = "EnvBeanA")
    public static class EnvBeanA {

        @Resource
        SessionContext ctx;

        public String readLabel() {
            return (String) ctx.lookup("java:comp/env/serviceLabel");
        }
    }

    @Stateless(name = "EnvBeanB")
    public static class EnvBeanB {

        @Resource
        SessionContext ctx;

        public String readLabel() {
            return (String) ctx.lookup("java:comp/env/serviceLabel");
        }
    }

    // --- 6. SessionContext restrictions in @Stateless @PostConstruct (§4.7.2) ---

    @Stateless
    public static class StatelessLifecycleCheckBean {

        static final AtomicBoolean CALLER_PRINCIPAL_REJECTED = new AtomicBoolean();
        static final AtomicBoolean CALLER_IN_ROLE_REJECTED = new AtomicBoolean();
        static final AtomicBoolean INVOKED_INTERFACE_REJECTED = new AtomicBoolean();

        @Resource
        SessionContext ctx;

        @PostConstruct
        void init() {
            try {
                ctx.getCallerPrincipal();
            } catch (IllegalStateException expected) {
                CALLER_PRINCIPAL_REJECTED.set(true);
            }
            try {
                ctx.isCallerInRole("ADMIN");
            } catch (IllegalStateException expected) {
                CALLER_IN_ROLE_REJECTED.set(true);
            }
            try {
                ctx.getInvokedBusinessInterface();
            } catch (IllegalStateException expected) {
                INVOKED_INTERFACE_REJECTED.set(true);
            }
        }

        public String ping() {
            return "ok";
        }
    }

    private static SeContainer startContainer(EjbJarDescriptor xml, Class<?>... beans) {
        Class<?>[] all = new Class<?>[beans.length + 7];
        all[0] = EjbAsyncInterceptor.class;
        all[1] = EjbStatelessPoolInterceptor.class;
        all[2] = EjbSecurityInterceptor.class;
        all[3] = EjbConcurrencyInterceptor.class;
        all[4] = EjbTransactionInterceptor.class;
        all[5] = EjbStatefulInterceptor.class;
        all[6] = EjbXmlInterceptor.class;
        System.arraycopy(beans, 0, all, 7, beans.length);
        return SeContainerInitializer.newInstance()
                .disableDiscovery()
                .addExtensions(xml != null ? new EjbLiteExtension(xml) : new EjbLiteExtension())
                .addBeanClasses(all)
                .initialize();
    }

    @Test
    void singletonReadToWriteLoopbackThrowsIllegalLoopbackException() {
        try (SeContainer container = startContainer(null, LoopbackSingleton.class)) {
            LoopbackSingleton singleton = container.select(LoopbackSingleton.class).get();
            assertThrows(IllegalLoopbackException.class, singleton::readCallingWrite);
            assertEquals("read-ok", singleton.writeCallingRead());
        }
    }

    @Test
    void asyncCallViaLocalInterfacePropagatesInvokedBusinessInterface() throws Exception {
        try (SeContainer container = startContainer(null, AsyncViewBean.class, AsyncViewCaller.class)) {
            AsyncViewCaller caller = container.select(AsyncViewCaller.class).get();
            Class<?> observed = caller.callViaLocalInterface().get(5, TimeUnit.SECONDS);
            assertEquals(AsyncView.class, observed);
        }
    }

    @Test
    void singletonPreDestroyRunsInReverseDependsOnOrder() {
        SINGLETON_LIFECYCLE.clear();
        try (SeContainer container = startContainer(null, DependentSingleton.class, BaseSingleton.class)) {
            assertTrue(container.isRunning());
            assertEquals(List.of("init:Base", "init:Dependent"), SINGLETON_LIFECYCLE);
        }
        assertEquals(
                List.of("init:Base", "init:Dependent", "destroy:Dependent", "destroy:Base"),
                SINGLETON_LIFECYCLE
        );
    }

    @Test
    void statefulTimeoutEvictsInBackgroundWithoutClientCall() throws Exception {
        ExpiringStatefulBean.preDestroyLatch = new CountDownLatch(1);
        try (SeContainer container = startContainer(null, ExpiringStatefulBean.class)) {
            ExpiringStatefulBean stateful = container.select(ExpiringStatefulBean.class).get();
            assertEquals("pong", stateful.ping());

            // Without invoking the bean again, background evictor must destroy it after 150ms
            assertTrue(ExpiringStatefulBean.preDestroyLatch.await(3, TimeUnit.SECONDS),
                    "Background evictor should invoke @PreDestroy on expired @Stateful instance");

            assertThrows(NoSuchEJBException.class, stateful::ping);
        } finally {
            ExpiringStatefulBean.preDestroyLatch = null;
        }
    }

    @Test
    void perBeanCompEnvEntriesAreIsolated() {
        String xml = """
                <ejb-jar xmlns="https://jakarta.ee/xml/ns/jakartaee" version="4.0">
                  <enterprise-beans>
                    <session>
                      <ejb-name>EnvBeanA</ejb-name>
                      <ejb-class>%s</ejb-class>
                      <session-type>Stateless</session-type>
                      <env-entry>
                        <env-entry-name>serviceLabel</env-entry-name>
                        <env-entry-type>java.lang.String</env-entry-type>
                        <env-entry-value>alpha</env-entry-value>
                      </env-entry>
                    </session>
                    <session>
                      <ejb-name>EnvBeanB</ejb-name>
                      <ejb-class>%s</ejb-class>
                      <session-type>Stateless</session-type>
                      <env-entry>
                        <env-entry-name>serviceLabel</env-entry-name>
                        <env-entry-type>java.lang.String</env-entry-type>
                        <env-entry-value>beta</env-entry-value>
                      </env-entry>
                    </session>
                  </enterprise-beans>
                </ejb-jar>
                """.formatted(EnvBeanA.class.getName(), EnvBeanB.class.getName());

        EjbJarDescriptor descriptor = EjbJarXmlParser.parse(
                List.of(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8))));

        try (SeContainer container = startContainer(descriptor, EnvBeanA.class, EnvBeanB.class)) {
            EnvBeanA a = container.select(EnvBeanA.class).get();
            EnvBeanB b = container.select(EnvBeanB.class).get();
            assertEquals("alpha", a.readLabel());
            assertEquals("beta", b.readLabel());
        }
    }

    @Test
    void statelessPostConstructEnforcesSessionContextRestrictions() {
        StatelessLifecycleCheckBean.CALLER_PRINCIPAL_REJECTED.set(false);
        StatelessLifecycleCheckBean.CALLER_IN_ROLE_REJECTED.set(false);
        StatelessLifecycleCheckBean.INVOKED_INTERFACE_REJECTED.set(false);

        try (SeContainer container = startContainer(null, StatelessLifecycleCheckBean.class)) {
            StatelessLifecycleCheckBean bean = container.select(StatelessLifecycleCheckBean.class).get();
            assertEquals("ok", bean.ping());
            assertTrue(StatelessLifecycleCheckBean.CALLER_PRINCIPAL_REJECTED.get());
            assertTrue(StatelessLifecycleCheckBean.CALLER_IN_ROLE_REJECTED.get());
            assertTrue(StatelessLifecycleCheckBean.INVOKED_INTERFACE_REJECTED.get());
        }
    }
}
