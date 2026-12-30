package iped.engine.webapi;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import java.lang.reflect.Proxy;

import javax.ws.rs.WebApplicationException;

import org.junit.Test;

import iped.data.IIPEDSource;

public class SourcesTest {

    /** Source with documents 0 and 2 only. */
    private static IIPEDSource source() {
        int[] docs = { 5, -1, 0 };
        return (IIPEDSource) Proxy.newProxyInstance(SourcesTest.class.getClassLoader(),
                new Class<?>[] { IIPEDSource.class }, (proxy, method, args) -> {
                    if (method.getName().equals("getLuceneId")) {
                        return docs[(Integer) args[0]];
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    @Test
    public void existingDocuments() {
        assertEquals(5, Sources.getLuceneId(source(), 0));
        assertEquals(0, Sources.getLuceneId(source(), 2));
    }

    @Test
    public void missingDocumentsReturn404() {
        for (int id : new int[] { -1, 1, 3, Integer.MAX_VALUE }) {
            try {
                Sources.getItem(source(), id);
                fail("expected WebApplicationException for " + id);
            } catch (WebApplicationException e) {
                assertEquals(404, e.getResponse().getStatus());
                assertEquals("document not found: " + id, e.getResponse().getEntity());
            }
        }
    }
}
