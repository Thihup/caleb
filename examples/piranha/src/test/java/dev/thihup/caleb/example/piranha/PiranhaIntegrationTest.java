package dev.thihup.caleb.example.piranha;

import cloud.piranha.embedded.EmbeddedPiranha;
import cloud.piranha.embedded.EmbeddedRequest;
import cloud.piranha.embedded.EmbeddedRequestBuilder;
import cloud.piranha.embedded.EmbeddedResponse;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PiranhaIntegrationTest {

    @Test
    void ejbLiteWorksEndToEndInEmbeddedPiranha() throws Exception {
        EmbeddedPiranha piranha = PiranhaExampleMain.start();
        try {
            EmbeddedResponse hello1 = get(piranha, "/hello", "name", "Jakarta", null);
            assertEquals(200, hello1.getStatus());
            assertTrue(hello1.getResponseAsString().contains("Hello Jakarta"), hello1.getResponseAsString());
            assertTrue(hello1.getResponseAsString().contains("visit=1"), hello1.getResponseAsString());
            assertTrue(hello1.getResponseAsString().contains("started=true"), hello1.getResponseAsString());
            assertTrue(hello1.getResponseAsString().contains("caller=ANONYMOUS"), hello1.getResponseAsString());
            assertTrue(hello1.getResponseAsString().contains("txActive=true"), hello1.getResponseAsString());

            EmbeddedResponse hello2 = get(piranha, "/hello", null, null, null);
            assertEquals(200, hello2.getStatus());
            assertTrue(hello2.getResponseAsString().contains("visit=2"), hello2.getResponseAsString());

            // Unauthenticated request to @RolesAllowed("ADMIN") must fail with 403
            EmbeddedResponse unauthAdmin = get(piranha, "/admin", null, null, null);
            assertEquals(403, unauthAdmin.getStatus());

            // Authenticated user without ADMIN role must fail with 403
            EmbeddedResponse guestAdmin = get(piranha, "/admin", null, null, basicAuth("guest", "guest"));
            assertEquals(403, guestAdmin.getStatus());

            // Authenticated ADMIN user succeeds via ServletEjbBridgeListener
            EmbeddedResponse okAdmin = get(piranha, "/admin", null, null, basicAuth("admin", "secret"));
            assertEquals(200, okAdmin.getStatus());
            assertEquals("Admin admin | visits=2", okAdmin.getResponseAsString());

            // @Stateful bean + @Remove
            EmbeddedResponse cart = get(piranha, "/cart", null, null, null);
            assertEquals(200, cart.getStatus());
            assertEquals("items=book,coffee | removed=true", cart.getResponseAsString());
        } finally {
            piranha.stop().destroy();
        }
    }

    private static EmbeddedResponse get(EmbeddedPiranha piranha,
                                        String pathInfo,
                                        String paramName,
                                        String paramValue,
                                        String authHeader) throws Exception {
        EmbeddedRequestBuilder builder = new EmbeddedRequestBuilder()
                .servletPath("/api")
                .pathInfo(pathInfo);
        if (paramName != null && paramValue != null) {
            builder.parameter(paramName, paramValue);
        }
        if (authHeader != null) {
            builder.header("Authorization", authHeader);
        }
        EmbeddedRequest request = builder.build();
        EmbeddedResponse response = new EmbeddedResponse();
        piranha.service(request, response);
        return response;
    }

    private static String basicAuth(String user, String pass) {
        return "Basic " + Base64.getEncoder().encodeToString((user + ":" + pass).getBytes(StandardCharsets.UTF_8));
    }
}
