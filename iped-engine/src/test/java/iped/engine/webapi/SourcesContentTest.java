package iped.engine.webapi;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.io.SequenceInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.ws.rs.GET;
import javax.ws.rs.Path;
import javax.ws.rs.WebApplicationException;
import javax.ws.rs.core.Context;
import javax.ws.rs.core.Response;
import javax.ws.rs.core.StreamingOutput;

import org.glassfish.grizzly.http.server.HttpServer;
import org.glassfish.grizzly.http.server.Request;
import org.glassfish.jersey.grizzly2.httpserver.GrizzlyHttpServerFactory;
import org.glassfish.jersey.server.ResourceConfig;
import org.junit.Test;

import iped.engine.data.Item;

public class SourcesContentTest {

    private final AtomicBoolean closed = new AtomicBoolean();

    /** Item with a length, and a content that can be different, or null if it can not be read. */
    private Item item(Long length, byte[] content) {
        Item item = new Item() {
            @Override
            public BufferedInputStream getBufferedInputStream() throws IOException {
                if (content == null) {
                    throw new IOException("evidence not found");
                }
                return new BufferedInputStream(new ByteArrayInputStream(content)) {
                    @Override
                    public void close() throws IOException {
                        closed.set(true);
                        super.close();
                    }
                };
            }
        };
        item.setId(7);
        item.setLength(length);
        return item;
    }

    private static void assertNotFound(Item item) {
        try {
            Sources.checkContent(item);
        } catch (WebApplicationException e) {
            assertEquals(404, e.getResponse().getStatus());
            assertTrue(e.getResponse().getEntity().toString().startsWith("content not found: 7"));
            return;
        }
        fail("expected WebApplicationException");
    }

    @Test
    public void readableContent() {
        Sources.checkContent(item(3L, new byte[] { 0, 1, 2 }));
        assertTrue(closed.get());
    }

    @Test
    public void emptyContentOfMissingEvidenceReturns404() {
        assertNotFound(item(3L, new byte[0]));
        assertTrue(closed.get());
    }

    @Test
    public void unreadableContentReturns404() {
        assertNotFound(item(3L, null));
    }

    @Test
    public void contentRequest() throws Exception {
        Item item = item(3L, new byte[] { 0, 1, 2 });
        item.setName("file.bin");
        Response response = Content.getResponse(item, null);
        assertEquals(200, response.getStatus());
        assertEquals("3", response.getHeaderString("Content-Length"));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ((StreamingOutput) response.getEntity()).write(out);
        assertArrayEquals(new byte[] { 0, 1, 2 }, out.toByteArray());
    }

    @Test
    public void contentRequestOfMissingEvidenceReturns404() {
        try {
            Content.getResponse(item(3L, new byte[0]), null);
            fail("expected WebApplicationException");
        } catch (WebApplicationException e) {
            assertEquals(404, e.getResponse().getStatus());
        }
    }

    @Test
    public void itemsWithoutContentAreNotAnError() {
        Sources.checkContent(item(0L, new byte[0]));
        Sources.checkContent(item(null, new byte[0]));
    }

    /** Item without text in the cache, so /text has to parse the content. */
    private static Item itemWithoutText(byte[] content) {
        Item item = new Item() {
            @Override
            public Reader getTextReader() {
                return null;
            }

            @Override
            public BufferedInputStream getBufferedInputStream() throws IOException {
                if (content == null) {
                    throw new IOException("evidence not found");
                }
                return new BufferedInputStream(new ByteArrayInputStream(content));
            }
        };
        item.setId(7);
        item.setLength(3L);
        return item;
    }

    @Test
    public void textRequestOfUnreadableContentReturns404() throws Exception {
        for (byte[] content : new byte[][] { new byte[0], null }) {
            try {
                Text.getText(null, itemWithoutText(content), 0, Text.NO_MAX_CHARS);
                fail("expected WebApplicationException");
            } catch (WebApplicationException e) {
                assertEquals(404, e.getResponse().getStatus());
            }
        }
    }

    private static final int LENGTH = 1_000_000;

    /** Serves items with LENGTH bytes, but with a content that can be incomplete. */
    @Path("/")
    public static class IncompleteContent {

        @Context
        private Request request;

        private Response response(int available, boolean error) {
            Item item = new Item() {
                @Override
                public BufferedInputStream getBufferedInputStream() {
                    InputStream end = new InputStream() {
                        @Override
                        public int read() throws IOException {
                            if (error) {
                                throw new IOException("read error");
                            }
                            return -1;
                        }
                    };
                    return new BufferedInputStream(
                            new SequenceInputStream(new ByteArrayInputStream(new byte[available]), end));
                }
            };
            item.setId(7);
            item.setName("file.bin");
            item.setLength((long) LENGTH);
            return Content.getResponse(item, request);
        }

        @GET
        @Path("complete")
        public Response complete() {
            return response(LENGTH, false);
        }

        @GET
        @Path("truncated")
        public Response truncated() {
            return response(LENGTH / 2, false);
        }

        @GET
        @Path("error")
        public Response error() {
            return response(LENGTH / 2, true);
        }

        @GET
        @Path("one-byte")
        public Response oneByte() {
            return response(1, false);
        }
    }

    @Test
    public void incompleteContentDoesNotBlockTheClient() throws Exception {
        HttpServer server = GrizzlyHttpServerFactory.createHttpServer(URI.create("http://127.0.0.1:0/"),
                new ResourceConfig(IncompleteContent.class));
        try {
            String url = "http://127.0.0.1:" + server.getListeners().iterator().next().getPort() + "/";

            HttpResponse<byte[]> response = get(url + "complete");
            assertEquals(200, response.statusCode());
            assertEquals(LENGTH, response.body().length);

            // nothing was sent yet, so the error can be reported
            assertEquals(500, get(url + "one-byte").statusCode());

            for (String path : new String[] { "truncated", "error" }) {
                try {
                    get(url + path);
                    fail("expected IOException: " + path);
                } catch (HttpTimeoutException e) {
                    throw new AssertionError("the client was blocked: " + path, e);
                } catch (IOException expected) {
                    // the connection was closed before the end of the content
                }
            }
        } finally {
            server.shutdownNow();
        }
    }

    private static HttpResponse<byte[]> get(String url) throws Exception {
        // with HTTP/2 the client asks for an upgrade, and the server closes the connection
        // after the response, so the problem would not happen
        HttpRequest request = HttpRequest.newBuilder(URI.create(url)).version(HttpClient.Version.HTTP_1_1).build();
        try {
            return HttpClient.newHttpClient().sendAsync(request, HttpResponse.BodyHandlers.ofByteArray()).get(10,
                    TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            throw new HttpTimeoutException(url);
        } catch (ExecutionException e) {
            throw e.getCause() instanceof IOException ? (IOException) e.getCause() : e;
        }
    }
}
