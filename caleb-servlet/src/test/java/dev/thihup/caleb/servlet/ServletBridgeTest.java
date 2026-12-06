package dev.thihup.caleb.servlet;

import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletContextEvent;
import jakarta.servlet.ServletRequestEvent;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SuppressWarnings("try")
class ServletBridgeTest {

    private static HttpServletRequest mockRequest(String principalName, Set<String> roles) {
        Principal principal = principalName != null ? () -> principalName : null;
        return (HttpServletRequest) Proxy.newProxyInstance(
                ServletBridgeTest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUserPrincipal" -> principal;
                    case "isUserInRole" -> args != null && args.length == 1 && roles.contains(args[0]);
                    default -> null;
                });
    }

    private static ServletContext mockServletContext(String ejbJarXml) {
        return (ServletContext) Proxy.newProxyInstance(
                ServletBridgeTest.class.getClassLoader(),
                new Class<?>[]{ServletContext.class},
                (proxy, method, args) -> {
                    if ("getResourceAsStream".equals(method.getName())
                            && args != null && args.length == 1
                            && "/WEB-INF/ejb-jar.xml".equals(args[0])
                            && ejbJarXml != null) {
                        return new ByteArrayInputStream(ejbJarXml.getBytes(StandardCharsets.UTF_8));
                    }
                    return null;
                });
    }

    @Test
    void servletSecurityProviderReadsHttpRequestIdentityAndCleansUpOnRequestDestroyed() throws Exception {
        ServletEjbBridgeListener listener = new ServletEjbBridgeListener();
        ServletSecurityContextProvider provider = new ServletSecurityContextProvider();
        ServletContext ctx = mockServletContext(null);
        HttpServletRequest req = mockRequest("alice", Set.of("USER", "AUDITOR"));

        assertEquals(100, provider.priority());
        assertEquals("ANONYMOUS", provider.getCallerPrincipal().getName());
        assertFalse(provider.isCallerInRole("USER"));
        assertFalse(provider.isCallerInRole(null));

        ServletRequestEvent event = new ServletRequestEvent(ctx, req);
        listener.requestInitialized(event);
        try {
            assertEquals("alice", provider.getCallerPrincipal().getName());
            assertTrue(provider.isCallerInRole("USER"));
            assertTrue(provider.isCallerInRole("AUDITOR"));
            assertFalse(provider.isCallerInRole("ADMIN"));

            // Nested @RunAs overrides and restores HTTP identity cleanly
            try (AutoCloseable outer = provider.pushRunAs("TIER_1")) {
                assertEquals("TIER_1", provider.getCallerPrincipal().getName());
                assertTrue(provider.isCallerInRole("TIER_1"));
                assertFalse(provider.isCallerInRole("USER"));

                try (AutoCloseable inner = provider.pushRunAs("TIER_2")) {
                    assertEquals("TIER_2", provider.getCallerPrincipal().getName());
                    assertTrue(provider.isCallerInRole("TIER_2"));
                    assertFalse(provider.isCallerInRole("TIER_1"));
                }

                assertEquals("TIER_1", provider.getCallerPrincipal().getName());
                assertTrue(provider.isCallerInRole("TIER_1"));
            }

            assertEquals("alice", provider.getCallerPrincipal().getName());
            assertTrue(provider.isCallerInRole("USER"));
        } finally {
            listener.requestDestroyed(event);
        }

        // ThreadLocal must be cleared after requestDestroyed
        assertNull(ServletEjbBridgeListener.currentRequest());
        assertEquals("ANONYMOUS", provider.getCallerPrincipal().getName());
        assertFalse(provider.isCallerInRole("USER"));
    }

    @Test
    void captureContextPropagatesHttpPrincipalAndRunAsToWorkerThread() throws Exception {
        ServletEjbBridgeListener listener = new ServletEjbBridgeListener();
        ServletSecurityContextProvider provider = new ServletSecurityContextProvider();
        ServletContext ctx = mockServletContext(null);
        HttpServletRequest req = mockRequest("bob", Set.of("USER"));

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            ServletRequestEvent event = new ServletRequestEvent(ctx, req);
            listener.requestInitialized(event);
            Supplier<AutoCloseable> capturedHttpOnly;
            Supplier<AutoCloseable> capturedRunAs;
            try {
                capturedHttpOnly = provider.captureContext();
                try (AutoCloseable ignored = provider.pushRunAs("ASYNC_ADMIN")) {
                    capturedRunAs = provider.captureContext();
                }
            } finally {
                listener.requestDestroyed(event);
            }

            Future<String> httpResult = executor.submit(() -> {
                try (AutoCloseable ignored = capturedHttpOnly.get()) {
                    return provider.getCallerPrincipal().getName();
                }
            });
            assertEquals("bob", httpResult.get(5, TimeUnit.SECONDS));

            Future<String> runAsResult = executor.submit(() -> {
                try (AutoCloseable ignored = capturedRunAs.get()) {
                    return provider.getCallerPrincipal().getName() + ":" + provider.isCallerInRole("ASYNC_ADMIN");
                }
            });
            assertEquals("ASYNC_ADMIN:true", runAsResult.get(5, TimeUnit.SECONDS));

            // Worker thread state must be restored to anonymous after close
            Future<String> cleanResult = executor.submit(() -> provider.getCallerPrincipal().getName());
            assertEquals("ANONYMOUS", cleanResult.get(5, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void webInfDescriptorProviderDiscoversEjbJarXmlFromServletContext() throws Exception {
        ServletEjbBridgeListener listener = new ServletEjbBridgeListener();
        WebInfDescriptorProvider provider = new WebInfDescriptorProvider();
        assertEquals(100, provider.priority());
        assertTrue(provider.openEjbJarDescriptors(ServletBridgeTest.class.getClassLoader()).isEmpty());

        String sampleXml = "<ejb-jar version=\"4.0\"/>";
        ServletContext ctxWithXml = mockServletContext(sampleXml);
        ServletContextEvent initEvent = new ServletContextEvent(ctxWithXml);
        listener.contextInitialized(initEvent);
        try {
            List<InputStream> streams = provider.openEjbJarDescriptors(ServletBridgeTest.class.getClassLoader());
            assertEquals(1, streams.size());
            try (InputStream in = streams.get(0)) {
                assertEquals(sampleXml, new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
        } finally {
            listener.contextDestroyed(initEvent);
        }

        assertNull(ServletEjbBridgeListener.currentServletContext());
        assertTrue(provider.openEjbJarDescriptors(ServletBridgeTest.class.getClassLoader()).isEmpty());
    }
}
