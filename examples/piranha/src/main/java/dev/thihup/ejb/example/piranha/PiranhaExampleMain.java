package dev.thihup.ejb.example.piranha;

import cloud.piranha.core.api.WebApplicationRequest;
import cloud.piranha.core.impl.DefaultSecurityManager;
import cloud.piranha.core.impl.DefaultWebApplication;
import cloud.piranha.embedded.EmbeddedPiranha;
import cloud.piranha.embedded.EmbeddedPiranhaBuilder;
import cloud.piranha.embedded.EmbeddedRequest;
import cloud.piranha.embedded.EmbeddedRequestBuilder;
import cloud.piranha.embedded.EmbeddedResponse;
import cloud.piranha.extension.herring.HerringExtension;
import cloud.piranha.extension.weld.WeldExtension;
import dev.thihup.ejb.servlet.ServletEjbBridgeListener;
import org.jboss.weld.environment.servlet.EnhancedListener;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.Base64;
import java.util.Map;
import java.util.Set;

/**
 * Embedded Piranha (Java 21+) + Weld + Jakarta Beans Lite example.
 */
public final class PiranhaExampleMain {

    private PiranhaExampleMain() {
    }

    public static EmbeddedPiranha start() {
        DefaultWebApplication webApplication = new DefaultWebApplication();
        InMemorySecurityManager securityManager = new InMemorySecurityManager(Map.of(
                "admin", new UserAccount("secret", Set.of("ADMIN")),
                "guest", new UserAccount("guest", Set.of("USER"))
        ));
        securityManager.setWebApplication(webApplication);
        webApplication.getManager().setSecurityManager(securityManager);

        return new EmbeddedPiranhaBuilder()
                .webApplication(webApplication)
                .extension(HerringExtension.class)
                .extension(WeldExtension.class)
                .initializer(EnhancedListener.class)
                .listener(ServletEjbBridgeListener.class.getName())
                .filter("basicLoginFilter", BasicLoginFilter.class)
                .filterMapping("basicLoginFilter", "/api/*")
                .servletMapped(EjbDemoServlet.class, "/api/*")
                .buildAndStart();
    }

    public static void main(String[] args) throws Exception {
        EmbeddedPiranha piranha = start();
        try {
            EmbeddedRequest request = new EmbeddedRequestBuilder()
                    .servletPath("/api")
                    .pathInfo("/hello")
                    .parameter("name", "Piranha")
                    .build();
            EmbeddedResponse response = new EmbeddedResponse();
            piranha.service(request, response);
            System.out.println("Piranha + Jakarta Beans Lite response [" + response.getStatus() + "]: "
                    + response.getResponseAsString());
        } finally {
            piranha.stop().destroy();
        }
    }

    private record UserAccount(String password, Set<String> roles) {
    }

    static final class InMemorySecurityManager extends DefaultSecurityManager {

        private final Map<String, UserAccount> users;

        InMemorySecurityManager(Map<String, UserAccount> users) {
            this.users = users;
        }

        @Override
        public void login(HttpServletRequest request, String username, String password) throws ServletException {
            UserAccount account = users.get(username);
            if (account == null || !account.password().equals(password)) {
                throw new ServletException("Invalid credentials for user " + username);
            }
            if (request instanceof WebApplicationRequest webRequest) {
                webRequest.setUserPrincipal(() -> username);
            }
        }

        @Override
        public boolean isUserInRole(HttpServletRequest request, String role) {
            Principal principal = request.getUserPrincipal();
            if (principal == null) {
                return false;
            }
            UserAccount account = users.get(principal.getName());
            return account != null && account.roles().contains(role);
        }
    }

    public static final class BasicLoginFilter implements Filter {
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
