package iped.parsers.discord.cache;

import static org.junit.Assert.assertEquals;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Map;

import org.junit.Test;

/**
 * The HTTP headers and the times of a cache entry, in the layouts written by
 * HttpResponseInfo of Chromium since Chrome 20.
 */
public class CacheEntryTest {

    /** 2026-12-30 03:46:56 UTC, in microseconds since 1601 */
    private static final long REQUEST_TIME = 13443076016348936L;
    private static final long RESPONSE_TIME = 13443076016349534L;

    private static final int HAS_EXTRA_FLAGS = 1 << 31;
    private static final int HAS_ORIGINAL_RESPONSE_TIME = 1 << 2;

    private static byte[] responseInfo(int flags, int extraFlags) {
        byte[] headers = "HTTP/1.1 200\0content-type:text/html\0content-encoding:br\0\0".getBytes(StandardCharsets.ISO_8859_1);
        ByteBuffer buf = ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(buf.capacity() - 4).putInt(flags);
        if ((flags & HAS_EXTRA_FLAGS) != 0) {
            buf.putInt(extraFlags);
        }
        buf.putLong(REQUEST_TIME).putLong(RESPONSE_TIME);
        if ((extraFlags & HAS_ORIGINAL_RESPONSE_TIME) != 0) {
            buf.putLong(RESPONSE_TIME);
        }
        buf.putInt(headers.length).put(headers);
        return buf.array();
    }

    private static void assertResponse(int flags, int extraFlags) throws IOException {
        byte[] info = responseInfo(flags, extraFlags);
        CacheEntry entry = new CacheEntry(new ByteArrayInputStream(new byte[256]), Collections.emptyList(), Collections.emptyList()) {
            @Override
            public InputStream getResponseInfo() {
                return new ByteArrayInputStream(info);
            }
        };
        Map<String, String> response = entry.getHttpResponse();
        assertEquals("text/html", response.get("content-type"));
        assertEquals("br", response.get("content-encoding"));
        assertEquals(Long.toString(REQUEST_TIME), response.get("request_time"));
        assertEquals(Long.toString(RESPONSE_TIME), response.get("response_time"));
    }

    @Test
    public void testUpToChrome127() throws IOException {
        assertResponse(0x00040003, 0);
    }

    @Test
    public void testChrome128To131() throws IOException {
        assertResponse(0x80040003, 2);
    }

    @Test
    public void testChrome132AndLater() throws IOException {
        // 4: entry of an older version, updated by a newer one, 6: the usual value, 0x26:
        // requested without credentials (Chrome 160)
        for (int extraFlags : new int[] { 4, 6, 0x26 }) {
            assertResponse(0x80040003, extraFlags);
        }
    }
}
