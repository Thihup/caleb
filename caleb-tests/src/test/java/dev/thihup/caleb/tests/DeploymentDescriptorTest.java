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
import dev.thihup.caleb.spi.TransactionProvider;
import jakarta.annotation.Resource;
import jakarta.annotation.security.PermitAll;
import jakarta.ejb.EJB;
import jakarta.ejb.EJBAccessException;
import jakarta.ejb.EJBTransactionRequiredException;
import jakarta.ejb.NoSuchEJBException;
import jakarta.ejb.SessionContext;
import jakarta.ejb.Stateful;
import jakarta.ejb.StatefulTimeout;
import jakarta.ejb.Stateless;
import jakarta.ejb.TransactionAttribute;
import jakarta.ejb.TransactionAttributeType;
import jakarta.enterprise.inject.se.SeContainer;
import jakarta.enterprise.inject.se.SeContainerInitializer;
import jakarta.interceptor.AroundInvoke;
import jakarta.interceptor.ExcludeDefaultInterceptors;
import jakarta.interceptor.InvocationContext;
import jakarta.transaction.Status;
import jakarta.transaction.TransactionManager;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.Serial;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DeploymentDescriptorTest {

    public static class CustomXmlAppException extends RuntimeException {
        @Serial
        private static final long serialVersionUID = 1L;

        public CustomXmlAppException(String message) {
            super(message);
        }
    }

    public static class XmlDefaultInterceptor {
        @AroundInvoke
        public Object intercept(InvocationContext ctx) throws Exception {
            TRACE.add("default:" + ctx.getMethod().getName());
            return ctx.proceed();
        }
    }

    public static class XmlClassInterceptor {
        @AroundInvoke
        public Object intercept(InvocationContext ctx) throws Exception {
            TRACE.add("class:" + ctx.getMethod().getName());
            return ctx.proceed();
        }
    }

    public static class XmlMethodInterceptor {
        @AroundInvoke
        public Object intercept(InvocationContext ctx) throws Exception {
            TRACE.add("method:" + ctx.getMethod().getName());
            return ctx.proceed();
        }
    }

    private static final List<String> TRACE = new CopyOnWriteArrayList<>();

    @Stateless(name = "XmlOverriddenBean")
    public static class XmlOverriddenBean {

        @Resource
        private SessionContext sessionContext;

        @TransactionAttribute(TransactionAttributeType.SUPPORTS)
        public String mandatoryByXml(TransactionProvider txProvider) throws Exception {
            return "tx-status=" + txProvider.getTransactionManager().getStatus();
        }

        @PermitAll
        public String secretRestrictedByXml() {
            return "restricted-ok";
        }

        public String excludedByXml() {
            return "excluded";
        }

        public String overloadedMethod(String value) {
            TRACE.add("exec:overloaded(String)");
            return value + ":caller=" + sessionContext.getCallerPrincipal().getName();
        }

        @ExcludeDefaultInterceptors
        public String noDefaultInterceptors() {
            TRACE.add("exec:noDefaultInterceptors");
            return "clean";
        }

        public void throwCustomXmlAppException() {
            throw new CustomXmlAppException("declared-in-xml");
        }
    }

    @Stateless(name = "XmlMetaInfBean")
    public static class XmlMetaInfBean {

        @EJB
        private XmlMetaInfDownstream downstream;

        public String restrictedAction() {
            return downstream.whoami();
        }

        public void mandatoryAction() {
            // <container-transaction> in META-INF/ejb-jar.xml sets Mandatory
        }
    }

    @Stateless(name = "XmlMetaInfDownstream")
    public static class XmlMetaInfDownstream {
        @Resource
        private SessionContext sessionContext;

        public String whoami() {
            return sessionContext.getCallerPrincipal().getName()
                    + ":" + sessionContext.isCallerInRole("META_INF_RUNNER");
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
    void xmlDescriptorOverridesTransactionsSecurityExceptionsAndInterceptors() throws Exception {
        String xml = """
                <ejb-jar xmlns="https://jakarta.ee/xml/ns/jakartaee" version="4.0">
                    <enterprise-beans>
                        <session>
                            <ejb-name>XmlOverriddenBean</ejb-name>
                            <ejb-class>%s</ejb-class>
                            <session-type>Stateless</session-type>
                            <transaction-type>Container</transaction-type>
                            <security-identity>
                                <run-as>
                                    <role-name>XML_RUN_AS</role-name>
                                </run-as>
                            </security-identity>
                        </session>
                    </enterprise-beans>
                    <assembly-descriptor>
                        <method-permission>
                            <role-name>XML_ADMIN</role-name>
                            <method>
                                <ejb-name>XmlOverriddenBean</ejb-name>
                                <method-name>secretRestrictedByXml</method-name>
                            </method>
                        </method-permission>
                        <method-permission>
                            <unchecked/>
                            <method>
                                <ejb-name>XmlOverriddenBean</ejb-name>
                                <method-name>overloadedMethod</method-name>
                            </method>
                        </method-permission>
                        <exclude-list>
                            <method>
                                <ejb-name>XmlOverriddenBean</ejb-name>
                                <method-name>excludedByXml</method-name>
                            </method>
                        </exclude-list>
                        <container-transaction>
                            <method>
                                <ejb-name>XmlOverriddenBean</ejb-name>
                                <method-name>mandatoryByXml</method-name>
                            </method>
                            <trans-attribute>Mandatory</trans-attribute>
                        </container-transaction>
                        <application-exception>
                            <exception-class>%s</exception-class>
                            <rollback>false</rollback>
                            <inherited>true</inherited>
                        </application-exception>
                        <interceptor-binding>
                            <ejb-name>*</ejb-name>
                            <interceptor-class>%s</interceptor-class>
                        </interceptor-binding>
                        <interceptor-binding>
                            <ejb-name>XmlOverriddenBean</ejb-name>
                            <interceptor-class>%s</interceptor-class>
                        </interceptor-binding>
                        <interceptor-binding>
                            <ejb-name>XmlOverriddenBean</ejb-name>
                            <interceptor-class>%s</interceptor-class>
                            <method>
                                <method-name>overloadedMethod</method-name>
                                <method-params>
                                    <method-param>java.lang.String</method-param>
                                </method-params>
                            </method>
                        </interceptor-binding>
                    </assembly-descriptor>
                </ejb-jar>
                """.formatted(
                XmlOverriddenBean.class.getName(),
                CustomXmlAppException.class.getName(),
                XmlDefaultInterceptor.class.getName(),
                XmlClassInterceptor.class.getName(),
                XmlMethodInterceptor.class.getName()
        );

        EjbJarDescriptor parsed = EjbJarXmlParser.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
        assertEquals(1, parsed.sessionBeans().size());
        assertEquals(3, parsed.interceptorBindings().size());

        TRACE.clear();
        try (SeContainer container = newContainer(
                parsed,
                XmlOverriddenBean.class,
                XmlDefaultInterceptor.class,
                XmlClassInterceptor.class,
                XmlMethodInterceptor.class)) {
            XmlOverriddenBean bean = container.select(XmlOverriddenBean.class).get();
            TransactionProvider txProvider = container.select(TransactionProvider.class).get();
            TransactionManager tm = txProvider.getTransactionManager();

            // <container-transaction> Mandatory overrides @TransactionAttribute(SUPPORTS)
            assertThrows(EJBTransactionRequiredException.class, () -> bean.mandatoryByXml(txProvider));

            // <method-permission> overrides @PermitAll, and <exclude-list> denies permanently
            assertThrows(EJBAccessException.class, bean::secretRestrictedByXml);
            ThreadLocalSecurityContextProvider.setIdentity(() -> "xml-admin", Set.of("XML_ADMIN"));
            try {
                assertEquals("restricted-ok", bean.secretRestrictedByXml());
                assertThrows(EJBAccessException.class, bean::excludedByXml);
            } finally {
                ThreadLocalSecurityContextProvider.clearIdentity();
            }

            // Default (*) -> Class -> Method interceptor binding chain & <security-identity><run-as>
            TRACE.clear();
            String result = bean.overloadedMethod("hello");
            assertEquals("hello:caller=XML_RUN_AS", result);
            assertEquals(List.of(
                    "default:overloadedMethod",
                    "class:overloadedMethod",
                    "method:overloadedMethod",
                    "exec:overloaded(String)"
            ), List.copyOf(TRACE));

            // @ExcludeDefaultInterceptors skips '*' binding while keeping class binding
            TRACE.clear();
            assertEquals("clean", bean.noDefaultInterceptors());
            assertEquals(List.of(
                    "class:noDefaultInterceptors",
                    "exec:noDefaultInterceptors"
            ), List.copyOf(TRACE));

            // <application-exception><rollback>false</rollback> preserves active TX instead of wrapping/rolling back
            tm.begin();
            try {
                assertThrows(CustomXmlAppException.class, bean::throwCustomXmlAppException);
                assertNotEquals(Status.STATUS_MARKED_ROLLBACK, tm.getStatus());
                assertEquals(Status.STATUS_ACTIVE, tm.getStatus());
            } finally {
                tm.rollback();
            }
        }
    }

    @Test
    void metaInfEjbJarXmlIsLoadedAutomaticallyViaSpi() {
        try (SeContainer container = newContainer(
                EjbJarDescriptor.EMPTY,
                XmlMetaInfBean.class,
                XmlMetaInfDownstream.class)) {
            XmlMetaInfBean bean = container.select(XmlMetaInfBean.class).get();

            // META-INF/ejb-jar.xml declares META_INF_CALLER permission and Mandatory TX
            assertThrows(EJBAccessException.class, bean::restrictedAction);
            assertThrows(EJBTransactionRequiredException.class, bean::mandatoryAction);

            ThreadLocalSecurityContextProvider.setIdentity(() -> "meta-caller", Set.of("META_INF_CALLER"));
            try {
                assertEquals("META_INF_RUNNER:true", bean.restrictedAction());
            } finally {
                ThreadLocalSecurityContextProvider.clearIdentity();
            }
        }
    }

    @Stateful
    @StatefulTimeout(value = 10, unit = TimeUnit.MINUTES)
    public static class XmlStatefulTimeoutBean {
        public String ping() {
            return "alive";
        }
    }

    @Test
    void statefulTimeoutConfiguredViaXmlOverridesAnnotation() throws Exception {
        String xml = """
                <ejb-jar xmlns="https://jakarta.ee/xml/ns/jakartaee" version="4.0">
                    <enterprise-beans>
                        <session>
                            <ejb-name>XmlStatefulTimeoutBean</ejb-name>
                            <ejb-class>%s</ejb-class>
                            <session-type>Stateful</session-type>
                            <stateful-timeout>
                                <timeout>40</timeout>
                                <unit>Milliseconds</unit>
                            </stateful-timeout>
                        </session>
                        <session>
                            <ejb-name>DefaultMinutesBean</ejb-name>
                            <session-type>Stateful</session-type>
                            <stateful-timeout>
                                <timeout>2</timeout>
                            </stateful-timeout>
                        </session>
                    </enterprise-beans>
                </ejb-jar>
                """.formatted(XmlStatefulTimeoutBean.class.getName());

        EjbJarDescriptor descriptor = EjbJarXmlParser.parse(
                new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));

        EjbJarDescriptor.SessionBeanXml defaultMinutes = descriptor.findSessionBean("DefaultMinutesBean", null).orElseThrow();
        assertEquals(2L, defaultMinutes.statefulTimeout().timeout());
        assertEquals(TimeUnit.MINUTES, defaultMinutes.statefulTimeout().unit());

        try (SeContainer container = newContainer(descriptor, XmlStatefulTimeoutBean.class)) {
            XmlStatefulTimeoutBean bean = container.select(XmlStatefulTimeoutBean.class).get();
            assertEquals("alive", bean.ping());
            Thread.sleep(90L);
            assertThrows(NoSuchEJBException.class, bean::ping);
        }
    }
}
