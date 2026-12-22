package iped.engine.tika;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

import org.apache.cxf.jaxrs.client.WebClient;
import org.glassfish.jersey.server.ApplicationHandler;
import org.glassfish.jersey.server.ResourceConfig;
import org.junit.Test;

import com.sun.net.httpserver.HttpServer;

/**
 * Some APIs moved from the javax to the jakarta package in a new major version
 * of the same artifact, and only one version of an artifact is used. Both
 * packages are needed: javax by JAXB 2.3, Jersey 2 (the web API) and neo4j, and
 * jakarta by cxf, the REST client of the Tika recognisers of named entities
 * (e.g. NLTKNERecogniser). The classpath of the engine must have both.
 */
public class JavaxAndJakartaApisTest {

    @Test
    public void testBothPackages() throws Exception {
        for (String api : new String[] { "ws.rs.core.Response", "activation.DataHandler", "annotation.Priority" }) {
            assertNotNull(Class.forName("javax." + api));
            assertNotNull(Class.forName("jakarta." + api));
        }
    }

    @Test
    public void testJersey() {
        assertEquals(200, javax.ws.rs.core.Response.ok().build().getStatus());
        assertNotNull(new ApplicationHandler(new ResourceConfig()));
    }

    @Test
    public void testCxfClient() throws Exception {
        byte[] body = "{\"names\":[\"test\"]}".getBytes(StandardCharsets.UTF_8);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/nltk";
            // the same calls of NLTKNERecogniser
            try (jakarta.ws.rs.core.Response response = WebClient.create(url).accept(jakarta.ws.rs.core.MediaType.TEXT_HTML).post("text")) {
                assertEquals(200, response.getStatus());
                assertEquals(new String(body, StandardCharsets.UTF_8), response.readEntity(String.class));
            }
        } finally {
            server.stop(0);
        }
    }
}
