package dev.thihup.caleb.tests;

import dev.thihup.caleb.core.cdi.EjbLiteExtension;
import dev.thihup.caleb.core.descriptor.EjbJarDescriptor;
import dev.thihup.caleb.core.descriptor.EjbJarXmlParser;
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
import jakarta.ejb.AsyncResult;
import jakarta.ejb.Asynchronous;
import jakarta.ejb.EJB;
import jakarta.ejb.EJBAccessException;
import jakarta.ejb.EJBException;
import jakarta.ejb.SessionContext;
import jakarta.ejb.Stateless;
import jakarta.ejb.Timeout;
import jakarta.ejb.Timer;
import jakarta.ejb.TimerConfig;
import jakarta.ejb.TimerService;
import jakarta.enterprise.inject.se.SeContainer;
import jakarta.enterprise.inject.se.SeContainerInitializer;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Comprehensive Jakarta Enterprise Beans 4.0 Lite security and roles tests (Spec Chapter 12):
 * inheritance, method overrides, chained {@code @RunAs}, {@code <security-role-ref>},
 * overloaded XML {@code <method-permission>} / {@code <exclude-list>}, and {@code @Asynchronous} propagation.
 */
class SecurityRolesTest {

    @RolesAllowed("SUPER_ROLE")
    public static class BaseSecuredBean {

        public String inheritedFromSuperclass() {
            return "super-class-policy";
        }

        @RolesAllowed("SUPER_METHOD_ROLE")
        public String overriddenInSubclass() {
            return "base-impl";
        }

        @DenyAll
        public String deniedInSuperclass() {
            return "denied";
        }
    }

    @Stateless
    @RolesAllowed("SUB_ROLE")
    public static class SubSecuredBean extends BaseSecuredBean {

        @Override
        public String overriddenInSubclass() {
            return "sub-impl";
        }

        @PermitAll
        public String openToAll() {
            return "open";
        }

        public String subClassOnly() {
            return "sub-only";
        }
    }

    @Stateless
    @RolesAllowed("TIER_2")
    public static class Tier3TargetBean {

        @Resource
        SessionContext ctx;

        public String executeTier3() {
            return ctx.getCallerPrincipal().getName()
                    + ":" + ctx.isCallerInRole("TIER_2")
                    + ":" + ctx.isCallerInRole("TIER_1");
        }
    }

    @Stateless
    @RolesAllowed("TIER_1")
    @RunAs("TIER_2")
    public static class Tier2RelayBean {

        @EJB
        Tier3TargetBean tier3;

        public String relayToTier3() {
            return tier3.executeTier3();
        }

        public String relayAndFail() {
            String result = tier3.executeTier3();
            throw new IllegalStateException("boom after " + result);
        }
    }

    @Stateless
    @RolesAllowed("USER")
    @RunAs("TIER_1")
    public static class Tier1EntryBean {

        @EJB
        Tier2RelayBean tier2;

        @Resource
        SessionContext ctx;

        public String startChain() {
            String downstream = tier2.relayToTier3();
            return downstream + "|back=" + ctx.isCallerInRole("TIER_1");
        }

        public void startChainExpectingFailure() {
            tier2.relayAndFail();
        }
    }

    @Stateless
    @DeclareRoles({"APP_AUDITOR", "UNMAPPED_ROLE"})
    public static class RoleRefBean {

        @Resource
        SessionContext ctx;

        @PermitAll
        public boolean isAuditor() {
            return ctx.isCallerInRole("APP_AUDITOR");
        }

        @PermitAll
        public boolean isUnmapped() {
            return ctx.isCallerInRole("UNMAPPED_ROLE");
        }
    }

    @Stateless
    @PermitAll
    public static class OverloadedXmlSecuredBean {

        public String process(String text) {
            return "str:" + text;
        }

        public String process(int value) {
            return "int:" + value;
        }

        public String unionRolesMethod() {
            return "union-ok";
        }

        public String excludedByXml() {
            return "never";
        }
    }

    @Stateless
    public static class AsyncSecuredTargetBean {

        @Resource
        SessionContext ctx;

        @Asynchronous
        @RolesAllowed("ASYNC_WORKER")
        public Future<String> runSecuredAsync() {
            return new AsyncResult<>(ctx.getCallerPrincipal().getName() + ":" + ctx.isCallerInRole("ASYNC_WORKER"));
        }
    }

    @Stateless
    @RolesAllowed("USER")
    @RunAs("ASYNC_WORKER")
    public static class AsyncRunAsDispatcherBean {

        @EJB
        AsyncSecuredTargetBean target;

        public Future<String> dispatch() {
            return target.runSecuredAsync();
        }
    }

    @Stateless
    @RolesAllowed("TIMER_ROLE")
    public static class TimerSecuredTargetBean {

        @Resource
        SessionContext ctx;

        public String performScheduledWork() {
            return ctx.getCallerPrincipal().getName() + ":" + ctx.isCallerInRole("TIMER_ROLE");
        }
    }

    @Stateless
    @RunAs("TIMER_ROLE")
    public static class TimerRunAsBean {

        static volatile CompletableFuture<String> result = new CompletableFuture<>();

        @Resource
        TimerService timerService;

        @EJB
        TimerSecuredTargetBean target;

        @PermitAll
        public void scheduleOnce() {
            timerService.createSingleActionTimer(25L, new TimerConfig("runas-timer", false));
        }

        @Timeout
        public void onTimeout(Timer timer) {
            try {
                result.complete(target.performScheduledWork());
            } catch (Throwable t) {
                result.completeExceptionally(t);
            }
        }
    }

    private static SeContainer newContainer(EjbJarDescriptor xmlDescriptor, Class<?>... classes) {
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
                .addExtensions(new EjbLiteExtension(xmlDescriptor))
                .addBeanClasses(all)
                .initialize();
    }

    @Test
    void securityAnnotationInheritanceFollowsSpecRules() {
        try (SeContainer container = newContainer(EjbJarDescriptor.EMPTY, SubSecuredBean.class)) {
            SubSecuredBean bean = container.select(SubSecuredBean.class).get();

            // @PermitAll works anonymously
            assertEquals("open", bean.openToAll());
            assertThrows(EJBAccessException.class, bean::subClassOnly);
            assertThrows(EJBAccessException.class, bean::inheritedFromSuperclass);
            assertThrows(EJBAccessException.class, bean::overriddenInSubclass);

            // Caller with SUPER_ROLE can invoke un-overridden superclass method, but not subclass methods
            ThreadLocalSecurityContextProvider.setIdentity(() -> "superUser", Set.of("SUPER_ROLE"));
            try {
                assertEquals("super-class-policy", bean.inheritedFromSuperclass());
                assertThrows(EJBAccessException.class, bean::subClassOnly);
                assertThrows(EJBAccessException.class, bean::overriddenInSubclass);
                assertThrows(EJBAccessException.class, bean::deniedInSuperclass);
            } finally {
                ThreadLocalSecurityContextProvider.clearIdentity();
            }

            // Caller with SUB_ROLE can invoke subclass methods & overridden method (which uses SUB_ROLE, not SUPER_METHOD_ROLE)
            ThreadLocalSecurityContextProvider.setIdentity(() -> "subUser", Set.of("SUB_ROLE"));
            try {
                assertEquals("sub-only", bean.subClassOnly());
                assertEquals("sub-impl", bean.overriddenInSubclass());
                assertThrows(EJBAccessException.class, bean::inheritedFromSuperclass);
                assertThrows(EJBAccessException.class, bean::deniedInSuperclass);
            } finally {
                ThreadLocalSecurityContextProvider.clearIdentity();
            }
        }
    }

    @Test
    void chainedRunAsPropagatesAndRestoresIdentityOnNormalReturnAndException() {
        try (SeContainer container = newContainer(
                EjbJarDescriptor.EMPTY,
                Tier1EntryBean.class,
                Tier2RelayBean.class,
                Tier3TargetBean.class)) {
            Tier1EntryBean tier1 = container.select(Tier1EntryBean.class).get();
            Tier2RelayBean tier2 = container.select(Tier2RelayBean.class).get();
            Tier3TargetBean tier3 = container.select(Tier3TargetBean.class).get();

            ThreadLocalSecurityContextProvider.setIdentity(() -> "alice", Set.of("USER"));
            try {
                // Direct access to Tier2 and Tier3 is denied for USER
                assertThrows(EJBAccessException.class, tier2::relayToTier3);
                assertThrows(EJBAccessException.class, tier3::executeTier3);

                // Tier1 (@RunAs TIER_1) -> Tier2 (@RunAs TIER_2) -> Tier3 (@RolesAllowed TIER_2)
                assertEquals("TIER_2:true:false|back=true", tier1.startChain());

                // Caller identity restored to alice (USER) after chain returns
                assertThrows(EJBAccessException.class, tier2::relayToTier3);
                assertThrows(EJBAccessException.class, tier3::executeTier3);

                // Identity also restored cleanly when an exception unwinds the @RunAs chain
                assertThrows(EJBException.class, tier1::startChainExpectingFailure);
                assertThrows(EJBAccessException.class, tier2::relayToTier3);
                assertThrows(EJBAccessException.class, tier3::executeTier3);
            } finally {
                ThreadLocalSecurityContextProvider.clearIdentity();
            }
        }
    }

    @Test
    void securityRoleRefMapsLogicalRoleNameToRoleLink() {
        String xml = """
                <ejb-jar xmlns="https://jakarta.ee/xml/ns/jakartaee" version="4.0">
                    <enterprise-beans>
                        <session>
                            <ejb-name>RoleRefBean</ejb-name>
                            <ejb-class>%s</ejb-class>
                            <session-type>Stateless</session-type>
                            <security-role-ref>
                                <role-name>APP_AUDITOR</role-name>
                                <role-link>ADMIN</role-link>
                            </security-role-ref>
                        </session>
                    </enterprise-beans>
                </ejb-jar>
                """.formatted(RoleRefBean.class.getName());

        EjbJarDescriptor parsed = EjbJarXmlParser.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
        try (SeContainer container = newContainer(parsed, RoleRefBean.class)) {
            RoleRefBean bean = container.select(RoleRefBean.class).get();

            assertFalse(bean.isAuditor());
            ThreadLocalSecurityContextProvider.setIdentity(() -> "bob", Set.of("ADMIN"));
            try {
                assertTrue(bean.isAuditor());
                assertFalse(bean.isUnmapped());
            } finally {
                ThreadLocalSecurityContextProvider.clearIdentity();
            }
        }
    }

    @Test
    void xmlMethodPermissionsHandleOverloadedMethodsRoleUnionsAndExcludeList() {
        String xml = """
                <ejb-jar xmlns="https://jakarta.ee/xml/ns/jakartaee" version="4.0">
                    <enterprise-beans>
                        <session>
                            <ejb-name>OverloadedXmlSecuredBean</ejb-name>
                            <ejb-class>%s</ejb-class>
                            <session-type>Stateless</session-type>
                        </session>
                    </enterprise-beans>
                    <assembly-descriptor>
                        <method-permission>
                            <role-name>FINANCE</role-name>
                            <method>
                                <ejb-name>OverloadedXmlSecuredBean</ejb-name>
                                <method-name>process</method-name>
                                <method-params>
                                    <method-param>int</method-param>
                                </method-params>
                            </method>
                        </method-permission>
                        <method-permission>
                            <unchecked/>
                            <method>
                                <ejb-name>OverloadedXmlSecuredBean</ejb-name>
                                <method-name>process</method-name>
                                <method-params>
                                    <method-param>java.lang.String</method-param>
                                </method-params>
                            </method>
                        </method-permission>
                        <method-permission>
                            <role-name>ROLE_A</role-name>
                            <method>
                                <ejb-name>OverloadedXmlSecuredBean</ejb-name>
                                <method-name>unionRolesMethod</method-name>
                            </method>
                        </method-permission>
                        <method-permission>
                            <role-name>ROLE_B</role-name>
                            <method>
                                <ejb-name>OverloadedXmlSecuredBean</ejb-name>
                                <method-name>unionRolesMethod</method-name>
                            </method>
                        </method-permission>
                        <exclude-list>
                            <method>
                                <ejb-name>OverloadedXmlSecuredBean</ejb-name>
                                <method-name>excludedByXml</method-name>
                            </method>
                        </exclude-list>
                    </assembly-descriptor>
                </ejb-jar>
                """.formatted(OverloadedXmlSecuredBean.class.getName());

        EjbJarDescriptor parsed = EjbJarXmlParser.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
        try (SeContainer container = newContainer(parsed, OverloadedXmlSecuredBean.class)) {
            OverloadedXmlSecuredBean bean = container.select(OverloadedXmlSecuredBean.class).get();

            // process(String) is unchecked, process(int) requires FINANCE
            assertEquals("str:hi", bean.process("hi"));
            assertThrows(EJBAccessException.class, () -> bean.process(42));
            assertThrows(EJBAccessException.class, bean::unionRolesMethod);
            assertThrows(EJBAccessException.class, bean::excludedByXml);

            ThreadLocalSecurityContextProvider.setIdentity(() -> "cfo", Set.of("FINANCE"));
            try {
                assertEquals("int:42", bean.process(42));
                assertThrows(EJBAccessException.class, bean::excludedByXml);
            } finally {
                ThreadLocalSecurityContextProvider.clearIdentity();
            }

            // Both ROLE_A and ROLE_B satisfy unionRolesMethod()
            ThreadLocalSecurityContextProvider.setIdentity(() -> "userA", Set.of("ROLE_A"));
            try {
                assertEquals("union-ok", bean.unionRolesMethod());
            } finally {
                ThreadLocalSecurityContextProvider.clearIdentity();
            }
            ThreadLocalSecurityContextProvider.setIdentity(() -> "userB", Set.of("ROLE_B"));
            try {
                assertEquals("union-ok", bean.unionRolesMethod());
            } finally {
                ThreadLocalSecurityContextProvider.clearIdentity();
            }
        }
    }

    @Test
    void runAsIdentityPropagatesToAsynchronousTargetBean() throws Exception {
        try (SeContainer container = newContainer(
                EjbJarDescriptor.EMPTY,
                AsyncRunAsDispatcherBean.class,
                AsyncSecuredTargetBean.class)) {
            AsyncRunAsDispatcherBean dispatcher = container.select(AsyncRunAsDispatcherBean.class).get();
            AsyncSecuredTargetBean target = container.select(AsyncSecuredTargetBean.class).get();

            // Direct unauthenticated async call fails with EJBAccessException
            Future<String> denied = target.runSecuredAsync();
            ExecutionException execEx = assertThrows(ExecutionException.class, () -> denied.get(5, TimeUnit.SECONDS));
            assertTrue(execEx.getCause() instanceof EJBAccessException);

            // Via @RunAs("ASYNC_WORKER") dispatcher, async worker receives ASYNC_WORKER identity
            ThreadLocalSecurityContextProvider.setIdentity(() -> "carol", Set.of("USER"));
            try {
                String result = dispatcher.dispatch().get(5, TimeUnit.SECONDS);
                assertEquals("ASYNC_WORKER:true", result);
            } finally {
                ThreadLocalSecurityContextProvider.clearIdentity();
            }
        }
    }

    @Test
    void runAsIdentityPropagatesFromTimeoutCallbackToDownstreamBean() throws Exception {
        TimerRunAsBean.result = new CompletableFuture<>();
        try (SeContainer container = newContainer(
                EjbJarDescriptor.EMPTY,
                TimerRunAsBean.class,
                TimerSecuredTargetBean.class)) {
            TimerSecuredTargetBean target = container.select(TimerSecuredTargetBean.class).get();
            assertThrows(EJBAccessException.class, target::performScheduledWork);

            TimerRunAsBean timerBean = container.select(TimerRunAsBean.class).get();
            timerBean.scheduleOnce();

            assertEquals("TIMER_ROLE:true", TimerRunAsBean.result.get(5, TimeUnit.SECONDS));
        }
    }
}
