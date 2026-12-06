package dev.thihup.ejb.example.jetty;

import dev.thihup.ejb.servlet.ServletEjbBridgeListener;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.eclipse.jetty.ee10.servlet.FilterHolder;
import org.eclipse.jetty.ee10.servlet.ServletContextHandler;
import org.eclipse.jetty.ee10.servlet.ServletHolder;
import org.eclipse.jetty.ee10.servlet.security.ConstraintSecurityHandler;
import org.eclipse.jetty.security.HashLoginService;
import org.eclipse.jetty.security.UserStore;
import org.eclipse.jetty.security.authentication.BasicAuthenticator;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.util.security.Password;
import org.jboss.weld.environment.servlet.Listener;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.EnumSet;

/**
 * Embedded Eclipse Jetty 12 (EE10) + Weld Servlet + Jakarta Beans Lite example.
 */
public final class JettyExampleMain {

    private JettyExampleMain() {
    }

    public static Server start(int port) throws Exception {
        Server server = new Server(port);

        ServletContextHandler context = new ServletContextHandler(
                "/", ServletContextHandler.SESSIONS | ServletContextHandler.SECURITY);

        HashLoginService loginService = new HashLoginService("EJB Demo");
        UserStore userStore = new UserStore();
        userStore.addUser("admin", new Password("secret"), new String[]{"ADMIN"});
        userStore.addUser("guest", new Password("guest"), new String[]{"USER"});
        loginService.setUserStore(userStore);

        ConstraintSecurityHandler securityHandler = (ConstraintSecurityHandler) context.getSecurityHandler();
        securityHandler.setLoginService(loginService);
        securityHandler.setAuthenticator(new BasicAuthenticator());

        context.addEventListener(new Listener());
        context.addEventListener(new ServletEjbBridgeListener());
        context.addFilter(new FilterHolder(new BasicLoginFilter()), "/api/*", EnumSet.of(DispatcherType.REQUEST));
        context.addServlet(new ServletHolder(new EjbDemoServlet()), "/api/*");

        server.setHandler(context);
        server.start();
        return server;
    }

    public static void main(String[] args) throws Exception {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 8080;
        Server server = start(port);
        System.out.println("Jetty 12 + Jakarta Beans Lite running at " + server.getURI() + "api/hello");
        server.join();
    }

    static final class BasicLoginFilter implements Filter {
        @Override
        public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
                throws IOException, ServletException {
            if (request instanceof HttpServletRequest httpReq) {
                String auth = httpReq.getHeader("Authorization");
                if (auth != null && auth.startsWith("Basic ")) {
                    String decoded = new String(
                            Base64.getDecoder().decode(auth.substring("Basic ".length()).trim()),
                            StandardCharsets.UTF_8);
                    int sep = decoded.indexOf(':');
                    if (sep > 0) {
                        httpReq.login(decoded.substring(0, sep), decoded.substring(sep + 1));
                    }
                }
            }
            chain.doFilter(request, response);
        }
    }
}
