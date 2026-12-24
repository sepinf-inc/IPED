package iped.viewers.mplayer;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import iped.io.IStreamSource;
import iped.io.SeekableInputStream;

/**
 * Tests the server of the streams read by the media player.
 */
public class MediaStreamServerTest {

    private static final byte[] DATA = new byte[100000];

    static {
        for (int i = 0; i < DATA.length; i++) {
            DATA[i] = (byte) (i * 31 + 7);
        }
    }

    /**
     * Stream of bytes in memory.
     */
    private static class BytesStream extends SeekableInputStream {
        private final byte[] data;
        private int pos;

        BytesStream(byte[] data) {
            this.data = data;
        }

        @Override
        public void seek(long position) {
            pos = (int) position;
        }

        @Override
        public long position() {
            return pos;
        }

        @Override
        public long size() {
            return data.length;
        }

        @Override
        public int read() {
            return pos < data.length ? data[pos++] & 0xff : -1;
        }

        @Override
        public int read(byte[] b, int off, int len) {
            if (pos >= data.length) {
                return -1;
            }
            int n = Math.min(len, data.length - pos);
            System.arraycopy(data, pos, b, off, n);
            pos += n;
            return n;
        }
    }

    private static final IStreamSource SOURCE = new IStreamSource() {
        @Override
        public SeekableInputStream getSeekableInputStream() {
            throw new AssertionError("Must be read directly, without temporary files");
        }

        @Override
        public SeekableInputStream getDirectInputStream() {
            return new BytesStream(DATA);
        }

        @Override
        public SeekableByteChannel getSeekableByteChannel() {
            throw new UnsupportedOperationException();
        }

        @Override
        public File getTempFile() {
            throw new AssertionError("No temporary files");
        }
    };

    private MediaStreamServer server;

    @Before
    public void start() throws IOException {
        server = new MediaStreamServer();
    }

    @After
    public void stop() throws IOException {
        server.close();
    }

    private record Response(String head, byte[] body) {

        String header(String name) {
            for (String line : head.split("\r\n")) {
                if (line.regionMatches(true, 0, name + ":", 0, name.length() + 1)) {
                    return line.substring(name.length() + 1).trim();
                }
            }
            return null;
        }

        String status() {
            return head.substring(0, head.indexOf("\r\n"));
        }
    }

    private Response request(String request) throws IOException {
        try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), server.getPort())) {
            OutputStream out = socket.getOutputStream();
            out.write(request.getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            byte[] all = socket.getInputStream().readAllBytes();
            int end = 0;
            while (!(all[end] == '\r' && all[end + 1] == '\n' && all[end + 2] == '\r' && all[end + 3] == '\n')) {
                end++;
            }
            return new Response(new String(all, 0, end + 2, StandardCharsets.ISO_8859_1),
                    Arrays.copyOfRange(all, end + 4, all.length));
        }
    }

    private static String path(String url) {
        return url.substring(url.indexOf('/', "http://".length()));
    }

    @Test
    public void testWhole() throws IOException {
        String url = server.publish(SOURCE, "video.MP4");
        assertTrue(url, url.matches("http://127\\.0\\.0\\.1:[0-9]+/[0-9a-f]{32}/media\\.mp4"));
        Response r = request("GET " + path(url) + " HTTP/1.0\r\nHost: x\r\nIcy-MetaData: 1\r\n\r\n");
        assertEquals("HTTP/1.1 200 OK", r.status());
        assertEquals("bytes", r.header("Accept-Ranges"));
        assertEquals(String.valueOf(DATA.length), r.header("Content-Length"));
        assertArrayEquals(DATA, r.body());
    }

    @Test
    public void testRanges() throws IOException {
        String path = path(server.publish(SOURCE, "a.mkv"));
        Response r = request("GET " + path + " HTTP/1.0\r\nRange: bytes=1000-\r\n\r\n");
        assertEquals("HTTP/1.1 206 Partial Content", r.status());
        assertEquals("bytes 1000-99999/100000", r.header("Content-Range"));
        assertArrayEquals(Arrays.copyOfRange(DATA, 1000, DATA.length), r.body());

        r = request("GET " + path + " HTTP/1.1\r\nrange: bytes=10-19\r\n\r\n");
        assertEquals("10", r.header("Content-Length"));
        assertArrayEquals(Arrays.copyOfRange(DATA, 10, 20), r.body());

        // The last bytes
        r = request("GET " + path + " HTTP/1.1\r\nRange: bytes=-5\r\n\r\n");
        assertEquals("bytes 99995-99999/100000", r.header("Content-Range"));
        assertArrayEquals(Arrays.copyOfRange(DATA, 99995, 100000), r.body());

        // Beyond the end
        r = request("GET " + path + " HTTP/1.1\r\nRange: bytes=100000-\r\n\r\n");
        assertEquals("HTTP/1.1 416 Range Not Satisfiable", r.status());

        r = request("HEAD " + path + " HTTP/1.1\r\nRange: bytes=0-\r\n\r\n");
        assertEquals("100000", r.header("Content-Length"));
        assertEquals(0, r.body().length);
    }

    @Test
    public void testNotServed() throws IOException {
        String url = server.publish(SOURCE, "a.mp4");
        assertEquals("HTTP/1.1 404 Not Found", request("GET /0123456789abcdef0123456789abcdef/media.mp4 HTTP/1.0\r\n\r\n").status());
        assertEquals("HTTP/1.1 404 Not Found", request("GET /../../etc/passwd HTTP/1.0\r\n\r\n").status());
        assertEquals("HTTP/1.1 405 Method Not Allowed", request("POST " + path(url) + " HTTP/1.0\r\n\r\n").status());
        server.withdraw(url);
        assertEquals("HTTP/1.1 404 Not Found", request("GET " + path(url) + " HTTP/1.0\r\n\r\n").status());
    }

    @Test
    public void testReadRequest() throws IOException {
        MediaStreamServer.Request r = MediaStreamServer.readRequest(
                new ByteArrayInputStream("GET /a/b HTTP/1.0\nRange: bytes=5-9, 20-30\n\n".getBytes()));
        assertEquals("GET", r.method());
        assertEquals("/a/b", r.path());
        assertEquals(5, r.from());
        assertEquals(9, r.to());
        // Ignored if not valid
        r = MediaStreamServer.readRequest(new ByteArrayInputStream("GET / HTTP/1.0\r\nRange: bytes=9-5\r\n\r\n".getBytes()));
        assertEquals(-1, r.from());
        r = MediaStreamServer.readRequest(new ByteArrayInputStream("GET / HTTP/1.0\r\nRange: lines=1-2\r\n\r\n".getBytes()));
        assertEquals(-1, r.from());
        // Closed before the end of the header
        assertNull(MediaStreamServer.readRequest(new ByteArrayInputStream("GET / HTTP/1.0\r\n".getBytes())));
    }

    @Test(expected = IOException.class)
    public void testHeaderTooLong() throws IOException {
        byte[] header = new byte[20000];
        Arrays.fill(header, (byte) 'a');
        InputStream in = new ByteArrayInputStream(header);
        MediaStreamServer.readRequest(in);
    }

    /**
     * Part of the item can't be read: the stream ends there, and it is told.
     */
    @Test
    public void testReadError() throws IOException {
        IStreamSource broken = new IStreamSource() {
            @Override
            public SeekableInputStream getSeekableInputStream() {
                throw new AssertionError("Must be read directly");
            }

            @Override
            public SeekableInputStream getDirectInputStream() {
                return new BytesStream(DATA) {
                    @Override
                    public int read(byte[] b, int off, int len) {
                        if (position() >= 1000) {
                            throw new java.io.UncheckedIOException(new IOException("Bad sector"));
                        }
                        return super.read(b, off, (int) Math.min(len, 1000 - position()));
                    }
                };
            }

            @Override
            public SeekableByteChannel getSeekableByteChannel() {
                throw new UnsupportedOperationException();
            }

            @Override
            public File getTempFile() {
                throw new AssertionError("No temporary files");
            }
        };
        String url = server.publish(broken, "a.mp4");
        assertNull(server.getReadError(url));
        Response r = request("GET " + path(url) + " HTTP/1.0\r\n\r\n");
        assertEquals("HTTP/1.1 200 OK", r.status());
        assertEquals(1000, r.body().length);
        assertTrue(server.getReadError(url), server.getReadError(url).contains("Bad sector"));
        server.withdraw(url);
        assertNull(server.getReadError(url));
    }

    /**
     * The item can't be opened.
     */
    @Test
    public void testOpenError() throws IOException {
        IStreamSource missing = new IStreamSource() {
            @Override
            public SeekableInputStream getSeekableInputStream() {
                throw new AssertionError("Must be read directly");
            }

            @Override
            public SeekableInputStream getDirectInputStream() throws IOException {
                throw new IOException("Image not found");
            }

            @Override
            public SeekableByteChannel getSeekableByteChannel() {
                throw new UnsupportedOperationException();
            }

            @Override
            public File getTempFile() {
                throw new AssertionError("No temporary files");
            }
        };
        String url = server.publish(missing, "a.mp4");
        assertEquals("HTTP/1.1 500 Internal Server Error", request("GET " + path(url) + " HTTP/1.0\r\n\r\n").status());
        assertTrue(server.getReadError(url).contains("Image not found"));
    }

    @Test
    public void testExtension() {
        assertEquals(".mp4", MediaStreamServer.getExtension("a.b.MP4"));
        assertEquals("", MediaStreamServer.getExtension("noextension"));
        assertEquals("", MediaStreamServer.getExtension("a.m p4"));
        assertEquals("", MediaStreamServer.getExtension("a./x"));
        assertEquals("", MediaStreamServer.getExtension(null));
    }

    @Test
    public void testManyConnections() throws Exception {
        String path = path(server.publish(SOURCE, "a.mp4"));
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        // As the player when it seeks: one connection after the other
        for (int from = 0; from < DATA.length; from += 25000) {
            Response r = request("GET " + path + " HTTP/1.0\r\nRange: bytes=" + from + "-" + (from + 24999) + "\r\n\r\n");
            all.write(r.body());
        }
        assertArrayEquals(DATA, all.toByteArray());
    }
}
