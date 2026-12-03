package dev.thihup.ejb.servlet;

import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletContextEvent;
import jakarta.servlet.ServletContextListener;
import jakarta.servlet.ServletRequestEvent;
import jakarta.servlet.ServletRequestListener;
import jakarta.servlet.annotation.WebListener;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Thin bridge connecting the Jakarta Servlet container to Jakarta Beans Lite.
 * Captures ONLY what crosses the Servlet/EJB boundary (HTTP security principal/roles and
 * {@code ServletContext} for {@code WEB-INF/ejb-jar.xml}), leaving CDI scopes to the CDI container.
 */
@WebListener
public class ServletEjbBridgeListener implements ServletRequestListener, ServletContextListener {

    private static final ThreadLocal<HttpServletRequest> CURRENT_REQUEST = new ThreadLocal<>();
    private static volatile ServletContext currentServletContext;

    public ServletEjbBridgeListener() {
    }

    @Override
    public void contextInitialized(ServletContextEvent sce) {
        currentServletContext = sce.getServletContext();
    }

    @Override
    public void contextDestroyed(ServletContextEvent sce) {
        if (currentServletContext == sce.getServletContext()) {
            currentServletContext = null;
        }
    }

    @Override
    public void requestInitialized(ServletRequestEvent sre) {
        if (sre.getServletRequest() instanceof HttpServletRequest httpRequest) {
            CURRENT_REQUEST.set(httpRequest);
        }
    }

    @Override
    public void requestDestroyed(ServletRequestEvent sre) {
        CURRENT_REQUEST.remove();
    }

    static HttpServletRequest currentRequest() {
        return CURRENT_REQUEST.get();
    }

    static ServletContext currentServletContext() {
        return currentServletContext;
    }
}
