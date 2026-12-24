package iped.viewers.mplayer;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.SocketException;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import iped.data.IItemReader;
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
     * What can't be read is given as zeros, and what comes after it too, as the
     * player would take the end of the stream for the end of the file.
     */
    @Test
    public void testUnreadablePart() throws IOException {
        TestSource damaged = new TestSource(5 << 20).unreadable(1 << 20, (1 << 20) + 5000);
        String url = server.publish(damaged, "a.mp4");
        Response r = request("GET " + path(url) + " HTTP/1.0\r\n\r\n");
        assertEquals("HTTP/1.1 200 OK", r.status());
        byte[] expected = damaged.data.clone();
        Arrays.fill(expected, 1 << 20, (1 << 20) + 8192, (byte) 0);
        assertArrayEquals(expected, r.body());
        assertNull(server.getReadError(url));
        assertTrue(server.getUnreadable(url), server.getUnreadable(url).contains("Bad sector"));
        server.withdraw(url);
        assertNull(server.getUnreadable(url));
    }

    /**
     * Nothing can be read from a position on: the stream ends, and it is told.
     */
    @Test
    public void testReadError() throws IOException {
        TestSource damaged = new TestSource(5 << 20).unreadable(1 << 20, Long.MAX_VALUE);
        String url = server.publish(damaged, "a.mp4");
        assertNull(server.getReadError(url));
        Response r = request("GET " + path(url) + " HTTP/1.0\r\n\r\n");
        assertEquals("HTTP/1.1 200 OK", r.status());
        assertTrue(r.body().length + " bytes", r.body().length >= 1 << 20 && r.body().length <= 3 << 20);
        assertArrayEquals(Arrays.copyOf(damaged.data, 1 << 20), Arrays.copyOf(r.body(), 1 << 20));
        assertTrue(server.getReadError(url), server.getReadError(url).contains("Bad sector"));
        // The player asks again for what it did not get
        r = request("GET " + path(url) + " HTTP/1.0\r\nRange: bytes=4000000-\r\n\r\n");
        assertEquals(0, r.body().length);
        server.withdraw(url);
        assertNull(server.getReadError(url));
    }

    /**
     * Withdrawn while the player waits for something slow to read: the connection
     * ends, and the stream is closed when it can be.
     */
    @Test(timeout = 20000)
    public void testWithdrawnWhileReading() throws Exception {
        CountDownLatch reading = new CountDownLatch(1);
        CountDownLatch goOn = new CountDownLatch(1);
        TestSource slow = new TestSource(5 << 20);
        slow.before = (position, length) -> {
            reading.countDown();
            TestSource.await(goOn);
        };
        String url = server.publish(slow, "a.mp4");
        try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), server.getPort())) {
            socket.getOutputStream().write(("GET " + path(url) + " HTTP/1.0\r\n\r\n").getBytes());
            TestSource.await(reading);
            server.withdraw(url);
            try {
                assertEquals(-1, socket.getInputStream().read());
            } catch (SocketException e) {
                // Also an end
            }
        }
        goOn.countDown();
        while (slow.getOpen() > 0) {
            Thread.sleep(5);
        }
        assertEquals(0, slow.misused.get());
    }

    /**
     * The item is slow to read: MPlayer would take the connection as lost if it got
     * nothing for some time. It gets more fields of the header, and later the bytes
     * read before one by one.
     */
    @Test(timeout = 60000)
    public void testSlowItem() throws Exception {
        server.keepAlive = 40;
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch middle = new CountDownLatch(1);
        TestSource slow = new TestSource(3 * MediaReader.BLOCK);
        slow.before = (position, length) -> {
            TestSource.await(start);
            if (position + length > MediaReader.BLOCK) {
                TestSource.await(middle);
            }
        };
        String url = server.publish(slow, "a.mp4");
        try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), server.getPort())) {
            socket.getOutputStream().write(("GET " + path(url) + " HTTP/1.0\r\n\r\n").getBytes());
            InputStream in = new BufferedInputStream(socket.getInputStream());
            StringBuilder head = new StringBuilder();
            int fields = 0;
            while (head.indexOf("\r\n\r\n") < 0) {
                head.append((char) in.read());
                if (head.toString().endsWith("X-Reading: 1\r\n") && ++fields == 3) {
                    assertTrue(server.getWaitedTime(url) > 0);
                    start.countDown();
                }
            }
            assertTrue(head.toString(), head.toString().startsWith("HTTP/1.1 200 OK\r\n"));
            assertTrue(head.toString(), head.toString().contains("Content-Length: " + slow.data.length + "\r\n"));

            byte[] first = in.readNBytes(MediaReader.BLOCK - 32);
            assertArrayEquals(Arrays.copyOf(slow.data, first.length), first);
            // One by one, while nothing else can be read
            long begin = System.nanoTime();
            for (int i = first.length; i < first.length + 5; i++) {
                assertEquals(slow.data[i] & 0xFF, in.read());
            }
            long ms = (System.nanoTime() - begin) / 1_000_000;
            assertTrue(ms + " ms", ms > 100);
            middle.countDown();
            byte[] rest = in.readAllBytes();
            assertArrayEquals(Arrays.copyOfRange(slow.data, first.length + 5, slow.data.length), rest);
        }
    }

    /**
     * The player ended while it waited: it does not wait anymore.
     */
    @Test(timeout = 60000)
    public void testPlayerGoneWhileWaiting() throws Exception {
        server.keepAlive = 20;
        CountDownLatch goOn = new CountDownLatch(1);
        TestSource slow = new TestSource(5 << 20);
        slow.before = (position, length) -> {
            if (position > 0) {
                TestSource.await(goOn);
            }
        };
        String url = server.publish(slow, "a.mp4");
        try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), server.getPort())) {
            socket.getOutputStream()
                    .write(("GET " + path(url) + " HTTP/1.0\r\nRange: bytes=2000000-\r\n\r\n").getBytes());
            while (server.getWaitedTime(url) < 50) {
                Thread.sleep(5);
            }
        }
        long waited = 0;
        while (server.getServed() > 0 || server.getWaitedTime(url) > waited) {
            waited = server.getWaitedTime(url);
            Thread.sleep(30);
        }
        goOn.countDown();
    }

    /**
     * A read of an item does not return: it is told that the player waits, what was
     * read before is still given, another item can be played, and this one is left
     * at once. Its stream is closed when the read returns.
     */
    @Test(timeout = 60000)
    public void testItemThatDoesNotAnswer() throws Exception {
        CountDownLatch reading = new CountDownLatch(1);
        CountDownLatch goOn = new CountDownLatch(1);
        TestSource gone = new TestSource(20 << 20);
        gone.before = (position, length) -> {
            if (position + length > 10 << 20) {
                reading.countDown();
                TestSource.await(goOn);
            }
        };
        String url = server.publish(gone, "a.mp4");
        assertEquals(1000, request("GET " + path(url) + " HTTP/1.0\r\nRange: bytes=0-999\r\n\r\n").body().length);
        try (Socket stuck = new Socket(InetAddress.getLoopbackAddress(), server.getPort())) {
            stuck.getOutputStream()
                    .write(("GET " + path(url) + " HTTP/1.0\r\nRange: bytes=10485760-\r\n\r\n").getBytes());
            TestSource.await(reading);
            while (server.getWaitedTime(url) < 100) {
                Thread.sleep(5);
            }
            assertArrayEquals(Arrays.copyOf(gone.data, 1000),
                    request("GET " + path(url) + " HTTP/1.0\r\nRange: bytes=0-999\r\n\r\n").body());

            TestSource other = new TestSource(3 << 20);
            String otherUrl = server.publish(other, "b.mp4");
            assertArrayEquals(other.data, request("GET " + path(otherUrl) + " HTTP/1.0\r\n\r\n").body());
            assertEquals(1, gone.getOpen());

            server.withdraw(url);
            stuck.setSoTimeout(20000);
            try {
                stuck.getInputStream().readAllBytes();
            } catch (SocketTimeoutException e) {
                throw e;
            } catch (IOException e) {
                // Closed at once
            }
            assertEquals(1, gone.getOpen());
        }
        goOn.countDown();
        while (gone.getOpen() > 0) {
            Thread.sleep(5);
        }
        assertEquals(0, gone.misused.get());
    }

    /**
     * MPlayer was ended while it waited, as the user went elsewhere: it is seen
     * without sending anything, and nothing else is read for it.
     */
    @Test(timeout = 60000)
    public void testPlayerEndedWhileWaiting() throws Exception {
        CountDownLatch reading = new CountDownLatch(1);
        CountDownLatch goOn = new CountDownLatch(1);
        TestSource slow = new TestSource(20 << 20);
        slow.before = (position, length) -> {
            if (position >= 10 << 20) {
                reading.countDown();
                TestSource.await(goOn);
            }
        };
        String url = server.publish(slow, "a.mp4");
        assertEquals(10, request("GET " + path(url) + " HTTP/1.0\r\nRange: bytes=0-9\r\n\r\n").body().length);
        try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), server.getPort())) {
            socket.getOutputStream()
                    .write(("GET " + path(url) + " HTTP/1.0\r\nRange: bytes=10485760-\r\n\r\n").getBytes());
            TestSource.await(reading);
            // It is still there
            Thread.sleep(600);
            assertEquals(1, server.getServed());
        }
        long begin = System.nanoTime();
        while (server.getServed() > 0) {
            Thread.sleep(5);
        }
        assertTrue(System.nanoTime() - begin < 5_000_000_000L);
        goOn.countDown();
        assertEquals(10, request("GET " + path(url) + " HTTP/1.0\r\nRange: bytes=5242880-5242889\r\n\r\n").body().length);
        synchronized (slow) {
            // Just what was being read
            assertEquals(1, slow.reads.stream().filter(r -> r[0] >= 10 << 20).count());
        }
    }

    /**
     * All that can be served at once is: another connection waits a moment, as others
     * may just be ending.
     */
    @Test(timeout = 60000)
    public void testAllServed() throws Exception {
        String slow = path(server.publish(new TestSource(5 << 20), "a.mp4"));
        String path = path(server.publish(SOURCE, "b.mp4"));
        List<Socket> sockets = new ArrayList<>();
        try {
            for (int i = 0; i < 64; i++) {
                Socket socket = new Socket(InetAddress.getLoopbackAddress(), server.getPort());
                sockets.add(socket);
                socket.getOutputStream().write(("GET " + slow + " HTTP/1.0\r\n\r\n").getBytes());
                // Its request was read. It does not take the rest of what it gets
                assertEquals('H', socket.getInputStream().read());
            }
            assertEquals(64, server.getServed());
            FutureTask<Response> other = new FutureTask<>(() -> request("GET " + path + " HTTP/1.0\r\n\r\n"));
            new Thread(other).start();
            Thread.sleep(300);
            assertFalse(other.isDone());
            sockets.remove(0).close();
            assertArrayEquals(DATA, other.get(20, TimeUnit.SECONDS).body());
        } finally {
            for (Socket socket : sockets) {
                socket.close();
            }
        }
    }

    /**
     * Connections that ask for nothing do not keep the player from being served.
     */
    @Test(timeout = 60000)
    public void testConnectionsWithoutRequest() throws Exception {
        String path = path(server.publish(SOURCE, "a.mp4"));
        List<Socket> sockets = new ArrayList<>();
        try {
            for (int i = 0; i < 100; i++) {
                Socket socket = new Socket(InetAddress.getLoopbackAddress(), server.getPort());
                sockets.add(socket);
                socket.getOutputStream().write("GET /half".getBytes());
            }
            for (int i = 0; i < 5; i++) {
                assertArrayEquals(DATA, request("GET " + path + " HTTP/1.0\r\n\r\n").body());
            }
        } finally {
            for (Socket socket : sockets) {
                socket.close();
            }
        }
    }

    /**
     * A client that does not read what it asked for does not disturb the others.
     */
    @Test(timeout = 30000)
    public void testClientThatDoesNotRead() throws Exception {
        TestSource big = new TestSource(20 << 20);
        String url = server.publish(big, "a.mp4");
        try (Socket slow = new Socket(InetAddress.getLoopbackAddress(), server.getPort())) {
            slow.getOutputStream().write(("GET " + path(url) + " HTTP/1.0\r\n\r\n").getBytes());
            Thread.sleep(200);
            Response r = request("GET " + path(url) + " HTTP/1.0\r\nRange: bytes=15000000-15099999\r\n\r\n");
            assertArrayEquals(Arrays.copyOfRange(big.data, 15000000, 15100000), r.body());
            while (server.getServed() > 1) {
                Thread.sleep(5);
            }
            server.withdraw(url);
            // Its thread does not wait for it anymore
            while (server.getServed() > 0 || big.getOpen() > 0) {
                Thread.sleep(5);
            }
        }
    }

    @Test
    public void testOpen() throws IOException {
        String url = server.publish(SOURCE, "a.mp4");
        try (InputStream in = server.open(url)) {
            assertArrayEquals(DATA, in.readAllBytes());
        }
        server.withdraw(url);
        assertThrows(IOException.class, () -> server.open(url));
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
        // Playlists: FFmpeg could choose their demuxers by the extension
        assertEquals("", MediaStreamServer.getExtension("list.M3U8"));
        assertEquals("", MediaStreamServer.getExtension("list.m3u"));
        assertEquals("", MediaStreamServer.getExtension("a.mpd"));
        assertEquals("", MediaStreamServer.getExtension("a.sdp"));
    }

    /**
     * @param type
     *            extension of the type found by its content.
     */
    static IItemReader item(IStreamSource source, String type) {
        return (IItemReader) Proxy.newProxyInstance(MediaStreamServerTest.class.getClassLoader(),
                new Class<?>[] { IItemReader.class }, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getType":
                            return type;
                        case "getDirectInputStream":
                            return source.getDirectInputStream();
                        case "equals":
                            return proxy == args[0];
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        default:
                            return null;
                    }
                });
    }

    /**
     * The type of an item is known, whatever its name is.
     */
    @Test
    public void testExtensionOfType() throws Exception {
        assertEquals(".mpg", MediaStreamServer.getExtension(item(SOURCE, "mpg"), "holidays.jpg"));
        assertEquals(".mp4", MediaStreamServer.getExtension(item(SOURCE, "mp4"), "noextension"));
        assertEquals("", MediaStreamServer.getExtension(item(SOURCE, "m3u8"), "a.mp4"));
        // Not known, or not an item
        assertEquals(".avi", MediaStreamServer.getExtension(item(SOURCE, null), "a.avi"));
        assertEquals(".avi", MediaStreamServer.getExtension(item(SOURCE, ""), "a.avi"));
        assertEquals(".avi", MediaStreamServer.getExtension(SOURCE, "a.avi"));
        MediaStreamServer server = MediaStreamServer.get();
        String url = server.publish(item(SOURCE, "mpg"), "holidays.jpg");
        assertTrue(url, url.endsWith("/media.mpg"));
        server.withdraw(url);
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
