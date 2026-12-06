package dev.thihup.ejb.example.tomcat;

import dev.thihup.ejb.servlet.ServletEjbBridgeListener;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.catalina.Context;
import org.apache.catalina.LifecycleException;
import org.apache.catalina.startup.Tomcat;
import org.apache.tomcat.util.descriptor.web.FilterDef;
import org.apache.tomcat.util.descriptor.web.FilterMap;
import org.jboss.weld.environment.servlet.EnhancedListener;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Set;

/**
 * Embedded Apache Tomcat 10.1 + Weld Servlet + Jakarta Beans Lite example.
 */
public final class TomcatExampleMain {

    private TomcatExampleMain() {
    }

    public static Tomcat start(int port) throws LifecycleException, IOException {
        Path baseDir = Files.createTempDirectory("tomcat-ejb-lite-");
        baseDir.toFile().deleteOnExit();

        Tomcat tomcat = new Tomcat();
        tomcat.setBaseDir(baseDir.toAbsolutePath().toString());
        tomcat.setPort(port);
        tomcat.getConnector();

        tomcat.addUser("admin", "secret");
        tomcat.addRole("admin", "ADMIN");
        tomcat.addUser("guest", "guest");
        tomcat.addRole("guest", "USER");

        Context ctx = tomcat.addContext("", baseDir.toAbsolutePath().toString());
        ctx.addServletContainerInitializer(new EnhancedListener(), Set.of());
        ctx.addApplicationListener(ServletEjbBridgeListener.class.getName());

        FilterDef authFilterDef = new FilterDef();
        authFilterDef.setFilterName("basicLoginFilter");
        authFilterDef.setFilter(new BasicLoginFilter());
        ctx.addFilterDef(authFilterDef);

        FilterMap authFilterMap = new FilterMap();
        authFilterMap.setFilterName("basicLoginFilter");
        authFilterMap.addURLPattern("/api/*");
        ctx.addFilterMap(authFilterMap);

        Tomcat.addServlet(ctx, "ejbDemo", new EjbDemoServlet());
        ctx.addServletMappingDecoded("/api/*", "ejbDemo");

        tomcat.start();
        return tomcat;
    }

    public static void main(String[] args) throws Exception {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 8080;
        Tomcat tomcat = start(port);
        int actualPort = tomcat.getConnector().getLocalPort();
        System.out.println("Tomcat + Jakarta Beans Lite running at http://localhost:" + actualPort + "/api/hello");
        tomcat.getServer().await();
    }

    /**
     * Authenticates requests carrying an HTTP Basic header against Tomcat's Realm via
     * {@link HttpServletRequest#login(String, String)} so EJB {@code @RolesAllowed} can
     * validate both authenticated and unauthenticated calls.
     */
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
