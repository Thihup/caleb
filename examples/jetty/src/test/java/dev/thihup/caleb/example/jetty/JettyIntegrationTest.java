package dev.thihup.caleb.example.jetty;

import org.eclipse.jetty.server.Server;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JettyIntegrationTest {

    @Test
    void ejbLiteWorksEndToEndInEmbeddedJetty() throws Exception {
        Server server = JettyExampleMain.start(0);
        try {
            String baseUrl = server.getURI().toString().replaceAll("/$", "");
            HttpClient client = HttpClient.newHttpClient();

            HttpResponse<String> hello1 = client.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/api/hello?name=Jakarta")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, hello1.statusCode());
            assertTrue(hello1.body().contains("Hello Jakarta"), hello1.body());
            assertTrue(hello1.body().contains("visit=1"), hello1.body());
            assertTrue(hello1.body().contains("started=true"), hello1.body());
            assertTrue(hello1.body().contains("caller=ANONYMOUS"), hello1.body());
            assertTrue(hello1.body().contains("txActive=true"), hello1.body());

            HttpResponse<String> hello2 = client.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/api/hello")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, hello2.statusCode());
            assertTrue(hello2.body().contains("visit=2"), hello2.body());

            HttpResponse<String> unauthAdmin = client.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/api/admin")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(403, unauthAdmin.statusCode());

            HttpResponse<String> guestAdmin = client.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/api/admin"))
                            .header("Authorization", basicAuth("guest", "guest"))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(403, guestAdmin.statusCode());

            HttpResponse<String> okAdmin = client.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/api/admin"))
                            .header("Authorization", basicAuth("admin", "secret"))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, okAdmin.statusCode());
            assertEquals("Admin admin | visits=2", okAdmin.body());

            HttpResponse<String> cart = client.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/api/cart")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, cart.statusCode());
            assertEquals("items=book,coffee | removed=true", cart.body());
        } finally {
            server.stop();
        }
    }

    private static String basicAuth(String user, String pass) {
        return "Basic " + Base64.getEncoder().encodeToString((user + ":" + pass).getBytes(StandardCharsets.UTF_8));
    }
}
