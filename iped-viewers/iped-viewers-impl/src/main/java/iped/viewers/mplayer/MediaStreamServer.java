package iped.viewers.mplayer;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.data.IItemReader;
import iped.io.IStreamSource;
import iped.io.SeekableInputStream;

/**
 * Serves the streams of items to the media player over HTTP on the loopback
 * interface, with byte ranges, so that it can read and seek them without
 * temporary files. Each stream published gets an address with a random token,
 * which stops working when it is withdrawn.
 * <p>
 * Each item is read by a {@link MediaReader}, which is kept between the
 * requests: MPlayer makes a new one, in another connection, at each seek.
 */
public class MediaStreamServer {

    private static final Logger LOGGER = LoggerFactory.getLogger(MediaStreamServer.class);

    private static final Set<String> PLAYLIST_EXTENSIONS = Set.of("m3u8", "m3u", "mpd", "sdp");

    private static final int MAX_HEADER = 16384;

    /**
     * Time to get a request, in milliseconds.
     */
    private static final int TIMEOUT = 10000;

    /**
     * Most connections served at the same time, and most of those whose request did
     * not come yet: then the oldest one of these is closed.
     */
    private static final int MAX_CONNECTIONS = 64;
    private static final int MAX_WAITING = 32;

    /**
     * Most connections that wait to be accepted, and time in milliseconds that one
     * accepted waits to be served, if there are too many.
     */
    private static final int BACKLOG = 200;
    private static final int MAX_WAIT = 2000;

    /**
     * Bytes that may be read ahead of the player, kept in the socket, besides those
     * in the one of the player.
     */
    private static final int SEND_BUFFER = 1 << 16;

    /**
     * Time to wait for the item to be read before something is sent, in
     * milliseconds, and number of times that it can be done in the middle of the
     * data. MPlayer takes the connection as lost after 10 s without getting
     * anything, and the file as ended if it is not at the start of an answer.
     */
    private static final int KEEP_ALIVE = 8000;
    private static final int RESERVE = 32;

    // Shorter in tests
    volatile int keepAlive = KEEP_ALIVE;

    /**
     * While MPlayer waits, time in milliseconds after which it is seen if it was
     * ended.
     */
    private static final int CHECK_TIME = 250;

    private static MediaStreamServer instance;

    private final ServerSocket serverSocket;
    private final Thread acceptor;
    private final Map<String, Stream> streams = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();
    private final ThreadPoolExecutor executor;
    // Whose request did not come yet, the oldest one first
    private final Set<Socket> waiting = new LinkedHashSet<>();

    /**
     * An item published, and the connections that ask for it.
     */
    private record Stream(MediaReader reader, Set<Socket> sockets) {

        void close() {
            reader.close();
            for (Socket socket : sockets) {
                closeSocket(socket);
            }
        }
    }

    /**
     * @return the server, started on the first call.
     */
    public static synchronized MediaStreamServer get() throws IOException {
        if (instance == null) {
            instance = new MediaStreamServer();
        }
        return instance;
    }

    MediaStreamServer() throws IOException {
        // The address given to the player, whatever the preference for IPv6
        serverSocket = new ServerSocket(0, BACKLOG, InetAddress.getByAddress(new byte[] { 127, 0, 0, 1 }));
        executor = new ThreadPoolExecutor(0, MAX_CONNECTIONS, 30, TimeUnit.SECONDS, new SynchronousQueue<>(), r -> {
            Thread thread = new Thread(r, "MediaStreamServer-connection");
            thread.setDaemon(true);
            return thread;
        });
        acceptor = new Thread(this::accept, "MediaStreamServer");
        acceptor.setDaemon(true);
        acceptor.start();
    }

    /**
     * Makes the stream of an item available, until it is withdrawn. It starts to be
     * read at once.
     *
     * @param name
     *            of the item.
     * @return the address of the stream.
     */
    public String publish(IStreamSource source, String name) {
        return publish(source, name, getExtension(source, name));
    }

    /**
     * @param extension
     *            for the address, with its dot, or empty.
     */
    String publish(IStreamSource source, String name, String extension) {
        byte[] bytes = new byte[16];
        random.nextBytes(bytes);
        String token = HexFormat.of().formatHex(bytes);
        streams.put(token, new Stream(new MediaReader(source, name), ConcurrentHashMap.newKeySet()));
        return "http://127.0.0.1:" + serverSocket.getLocalPort() + "/" + token + "/media" + extension;
    }

    /**
     * Stops serving and reading a stream, which is closed as soon as what is being
     * read from it ends.
     */
    public void withdraw(String url) {
        String token = getToken(url.substring(url.indexOf("//") + 2));
        Stream stream = token == null ? null : streams.remove(token);
        if (stream != null) {
            stream.close();
        }
    }

    private MediaReader getReader(String url) {
        String token = getToken(url.substring(url.indexOf("//") + 2));
        Stream stream = token == null ? null : streams.get(token);
        return stream == null ? null : stream.reader();
    }

    /**
     * Reads an item published. What is read is kept for the player.
     *
     * @return a stream that ends with an error if the item is withdrawn.
     */
    public SeekableInputStream open(String url) throws IOException {
        MediaReader reader = getReader(url);
        if (reader == null) {
            throw new IOException("Not read anymore");
        }
        return reader.newInputStream();
    }

    /**
     * @return why the item of a stream published can't be read, or not up to its
     *         end, or null if it can. The parts that can't be read are given as
     *         zeros, if others after them can: they are not an error.
     */
    public String getReadError(String url) {
        MediaReader reader = getReader(url);
        return reader == null ? null : reader.getError();
    }

    /**
     * @return what is known about the parts of an item given as zeros because they
     *         can't be read, or null if there are none.
     */
    public String getUnreadable(String url) {
        MediaReader reader = getReader(url);
        return reader == null ? null : reader.getUnreadable();
    }

    /**
     * @return for how long the player waited for the item to be read, in
     *         milliseconds.
     */
    public long getWaitedTime(String url) {
        MediaReader reader = getReader(url);
        return reader == null ? 0 : reader.getWaitedTime();
    }

    /**
     * @return the extension for the address of an item: that of the type found by
     *         its content, as the one of its name may be wrong. FFmpeg uses it too
     *         to find the format, and trusts some more than the content: an MPEG
     *         video named as .jpg would be opened as a picture.
     */
    static String getExtension(IStreamSource source, String name) {
        String type = source instanceof IItemReader ? ((IItemReader) source).getType() : null;
        return getExtension(type == null || type.isEmpty() ? name : "." + type);
    }

    /**
     * @return the extension of a name for the address, with its dot, or "": not
     *         those of playlists, by which FFmpeg could choose a demuxer that opens
     *         other files or addresses.
     */
    static String getExtension(String name) {
        int dot = name == null ? -1 : name.lastIndexOf('.');
        if (dot < 0) {
            return "";
        }
        String extension = name.substring(dot + 1).toLowerCase(Locale.ROOT);
        return extension.matches("[a-z0-9]{1,8}") && !PLAYLIST_EXTENSIONS.contains(extension) ? "." + extension : "";
    }

    /**
     * @param path
     *            of a request, after the host if it is a whole address.
     */
    private static String getToken(String path) {
        String[] parts = path.split("/", -1);
        return parts.length > 1 && parts[1].matches("[0-9a-f]{32}") ? parts[1] : null;
    }

    private void accept() {
        while (!serverSocket.isClosed()) {
            Socket socket = null;
            try {
                socket = serverSocket.accept();
                addWaiting(socket);
                startToServe(socket);
            } catch (Throwable e) {
                // Also the errors, e.g. no more threads: other files must be played later
                if (socket != null) {
                    removeWaiting(socket);
                    closeSocket(socket);
                }
                if (serverSocket.isClosed()) {
                    return;
                }
                LOGGER.warn("Error accepting a connection of the media player", e);
                pause(50);
            }
        }
    }

    /**
     * If all the threads are busy, waits a moment: those of the connections just
     * closed may still be ending.
     */
    private void startToServe(Socket socket) {
        long end = System.nanoTime() + MAX_WAIT * 1_000_000L;
        while (true) {
            try {
                executor.execute(() -> serve(socket));
                return;
            } catch (RejectedExecutionException e) {
                if (serverSocket.isClosed() || System.nanoTime() > end) {
                    throw e;
                }
            }
            pause(5);
        }
    }

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            // Never interrupted
        }
    }

    private void addWaiting(Socket socket) {
        Socket oldest = null;
        synchronized (waiting) {
            if (waiting.size() >= MAX_WAITING) {
                oldest = waiting.iterator().next();
                waiting.remove(oldest);
            }
            waiting.add(socket);
        }
        if (oldest != null) {
            closeSocket(oldest);
        }
    }

    private void removeWaiting(Socket socket) {
        synchronized (waiting) {
            waiting.remove(socket);
        }
    }

    private static void closeSocket(Socket socket) {
        try {
            socket.close();
        } catch (IOException e) {
            LOGGER.debug("Error closing a connection of the media player: {}", e.toString());
        }
    }

    /**
     * A request, as far as it is needed here.
     *
     * @param from
     *            first byte of the range asked, or -1.
     * @param to
     *            last byte of the range asked, or -1 for the end of the stream.
     * @param suffix
     *            number of bytes asked at the end of the stream, or -1.
     */
    record Request(String method, String path, long from, long to, long suffix) {

        boolean isRanged() {
            return from >= 0 || suffix >= 0;
        }
    }

    /**
     * @return the request, or null if the connection was closed before the end of
     *         its header.
     */
    static Request readRequest(InputStream in) throws IOException {
        ByteArrayOutputStream header = new ByteArrayOutputStream();
        int newLines = 0;
        while (newLines < 2) {
            int c = in.read();
            if (c < 0) {
                return null;
            }
            if (c == '\n') {
                newLines++;
            } else if (c != '\r') {
                newLines = 0;
            }
            header.write(c);
            if (header.size() > MAX_HEADER) {
                throw new IOException("Header too long");
            }
        }
        String[] lines = header.toString(StandardCharsets.ISO_8859_1).split("\r?\n");
        String[] parts = lines[0].split(" ");
        if (parts.length < 2) {
            throw new IOException("Bad request: " + lines[0]);
        }
        long from = -1;
        long to = -1;
        long suffix = -1;
        for (String line : lines) {
            if (line.regionMatches(true, 0, "Range:", 0, 6)) {
                String value = line.substring(6).trim();
                if (value.regionMatches(true, 0, "bytes=", 0, 6)) {
                    // Just the first range, if more are asked
                    String range = value.substring(6).split(",")[0].trim();
                    int dash = range.indexOf('-');
                    try {
                        if (dash > 0) {
                            from = Long.parseLong(range.substring(0, dash).trim());
                            if (dash < range.length() - 1) {
                                to = Long.parseLong(range.substring(dash + 1).trim());
                            }
                        } else if (dash == 0) {
                            suffix = Long.parseLong(range.substring(1).trim());
                        }
                    } catch (NumberFormatException e) {
                        // Ignored, as the header itself
                        from = to = suffix = -1;
                    }
                    if (from < 0 && to >= 0 || to >= 0 && to < from) {
                        from = to = -1;
                    }
                }
            }
        }
        return new Request(parts[0], parts[1], from, to, suffix);
    }

    private void serve(Socket socket) {
        String request = null;
        try (socket) {
            Request req;
            try {
                socket.setSoTimeout(TIMEOUT);
                socket.setTcpNoDelay(true);
                socket.setSendBufferSize(SEND_BUFFER);
                req = readRequest(new BufferedInputStream(socket.getInputStream(), 1024));
            } finally {
                removeWaiting(socket);
            }
            if (req == null) {
                return;
            }
            request = req.method() + " " + req.path();
            OutputStream out = socket.getOutputStream();
            if (!req.method().equals("GET") && !req.method().equals("HEAD")) {
                writeStatus(out, "405 Method Not Allowed", 0, null);
                return;
            }
            String token = getToken(req.path());
            Stream stream = token == null ? null : streams.get(token);
            if (stream == null) {
                writeStatus(out, "404 Not Found", 0, null);
                return;
            }
            stream.sockets().add(socket);
            try {
                serve(req, stream.reader(), socket);
            } finally {
                stream.sockets().remove(socket);
            }
        } catch (SocketTimeoutException e) {
            LOGGER.debug("Media player request timed out: {}", request);
        } catch (IOException e) {
            // Usual when the player seeks or stops: it closes the connection
            LOGGER.debug("Media player request ended: {}: {}", request, e.toString());
        } catch (Throwable e) {
            // MPlayer asks again
            LOGGER.warn("Error serving a stream to the media player: " + request, e);
        }
    }

    private void serve(Request req, MediaReader reader, Socket socket) throws IOException {
        OutputStream out = socket.getOutputStream();
        long size;
        try {
            size = reader.getSize();
        } catch (IOException e) {
            writeStatus(out, "500 Internal Server Error", 0, null);
            return;
        }
        long from = req.suffix() >= 0 ? Math.max(0, size - req.suffix()) : Math.max(0, req.from());
        long to = req.to() >= 0 ? Math.min(req.to(), size - 1) : size - 1;
        if (req.isRanged() && (from >= size || from > to)) {
            writeStatus(out, "416 Range Not Satisfiable", 0, "Content-Range: bytes */" + size);
            return;
        }
        long length = Math.max(0, to - from + 1);
        StringBuilder header = new StringBuilder();
        header.append(req.isRanged() ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n");
        header.append("Content-Type: application/octet-stream\r\n");
        header.append("Accept-Ranges: bytes\r\n");
        header.append("Content-Length: ").append(length).append("\r\n");
        if (req.isRanged()) {
            header.append("Content-Range: bytes ").append(from).append('-').append(to).append('/').append(size)
                    .append("\r\n");
        }
        header.append("Cache-Control: no-store\r\n");
        header.append("Connection: close\r\n");
        if (req.method().equals("HEAD") || length == 0) {
            out.write(getBytes(header.append("\r\n")));
            return;
        }
        MediaReader.Place place = reader.goTo(from);
        try {
            give(reader, place, from, to, header, socket);
        } finally {
            reader.leave(place);
        }
    }

    /**
     * Waits for a block, while MPlayer does.
     *
     * @return null if it was not read in time: something must be sent, not to be
     *         taken as lost.
     */
    private byte[] waitFor(MediaReader reader, MediaReader.Place place, long position, Socket socket)
            throws IOException {
        long end = System.nanoTime() + keepAlive * 1_000_000L;
        while (true) {
            long left = (end - System.nanoTime()) / 1_000_000;
            byte[] block = reader.get(place, position, Math.min(left, CHECK_TIME));
            if (block != null || left <= CHECK_TIME) {
                return block;
            }
            if (isEnded(socket)) {
                reader.abandon(place);
                throw new EOFException("The player was ended");
            }
        }
    }

    private static boolean isEnded(Socket socket) {
        try {
            // It sends nothing after its request
            socket.setSoTimeout(1);
            return socket.getInputStream().read() < 0;
        } catch (SocketTimeoutException e) {
            return false;
        } catch (IOException e) {
            return true;
        }
    }

    /**
     * Gives the header and the bytes from a position to another.
     */
    private void give(MediaReader reader, MediaReader.Place place, long from, long to, StringBuilder header,
            Socket socket) throws IOException {
        OutputStream out = socket.getOutputStream();
        byte[] block;
        while ((block = waitFor(reader, place, from, socket)) == null) {
            // Another field of the header, not to be taken as lost while the item is read
            out.write(getBytes(header.append("X-Reading: 1\r\n")));
            header.setLength(0);
        }
        byte[] first = getBytes(header.append("\r\n"));
        long position = from;
        while (true) {
            int offset = (int) (position % MediaReader.BLOCK);
            int n = (int) Math.min(block.length - offset, to + 1 - position);
            if (n <= 0) {
                // Nothing else can be read
                out.write(first);
                return;
            }
            position += n;
            byte[] next = position > to ? null : reader.get(place, position, 0);
            int reserve = position > to || next != null ? 0 : Math.min(n - 1, RESERVE);
            if (first.length > 0) {
                // At once, with what the player asked for
                byte[] both = Arrays.copyOf(first, first.length + n - reserve);
                System.arraycopy(block, offset, both, first.length, n - reserve);
                out.write(both);
                first = new byte[0];
            } else {
                out.write(block, offset, n - reserve);
            }
            if (position > to) {
                return;
            }
            while (next == null) {
                next = waitFor(reader, place, position, socket);
                // The last bytes, one by one, while the item is read
                int m = next != null ? reserve : Math.min(reserve, 1);
                out.write(block, offset + n - reserve, m);
                reserve -= m;
            }
            block = next;
        }
    }

    private static byte[] getBytes(StringBuilder header) {
        return header.toString().getBytes(StandardCharsets.ISO_8859_1);
    }

    private static void writeStatus(OutputStream out, String status, long length, String extraHeader)
            throws IOException {
        StringBuilder header = new StringBuilder("HTTP/1.1 ").append(status).append("\r\n");
        if (extraHeader != null) {
            header.append(extraHeader).append("\r\n");
        }
        header.append("Content-Length: ").append(length).append("\r\nConnection: close\r\n\r\n");
        out.write(getBytes(header));
    }

    /**
     * @return the port, for tests.
     */
    int getPort() {
        return serverSocket.getLocalPort();
    }

    /**
     * @return the number of connections being served, for tests.
     */
    int getServed() {
        return executor.getActiveCount();
    }

    /**
     * Ends the server, for tests. Waits for the thread that accepts connections:
     * Windows may give the number of its socket to another one at once, whose
     * connections it would take then.
     */
    void close() throws IOException {
        serverSocket.close();
        try {
            acceptor.join(10000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        executor.shutdown();
        streams.values().forEach(Stream::close);
        streams.clear();
    }
}
