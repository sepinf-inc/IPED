package iped.engine.webapi;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.ws.rs.WebApplicationException;
import javax.ws.rs.core.Response;
import javax.ws.rs.core.StreamingOutput;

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
        Response response = Content.getResponse(item);
        assertEquals(200, response.getStatus());
        assertEquals("3", response.getHeaderString("Content-Length"));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ((StreamingOutput) response.getEntity()).write(out);
        assertArrayEquals(new byte[] { 0, 1, 2 }, out.toByteArray());
    }

    @Test
    public void contentRequestOfMissingEvidenceReturns404() {
        try {
            Content.getResponse(item(3L, new byte[0]));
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
}
