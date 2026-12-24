package iped.viewers.mplayer;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.io.IStreamSource;
import iped.io.SeekableInputStream;

/**
 * Serves the streams of items to the media player over HTTP on the loopback
 * interface, with byte ranges, so that it can read and seek them without
 * temporary files. Each stream published gets an address with a random token,
 * which stops working when it is withdrawn.
 */
public class MediaStreamServer {

    private static final Logger LOGGER = LoggerFactory.getLogger(MediaStreamServer.class);

    private static final Set<String> PLAYLIST_EXTENSIONS = Set.of("m3u8", "m3u", "mpd", "sdp");

    /**
     * Bytes that may be read ahead of the player, kept in the socket.
     */
    private static final int SEND_BUFFER = 2 << 20;

    private static final int MAX_HEADER = 16384;
    private static final int TIMEOUT = 30000;

    private static MediaStreamServer instance;

    private final ServerSocket serverSocket;
    private final Map<String, IStreamSource> streams = new ConcurrentHashMap<>();
    // Errors reading the items, by token
    private final Map<String, String> readErrors = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();
    private final AtomicInteger connections = new AtomicInteger();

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
        serverSocket = new ServerSocket(0, 50, InetAddress.getByAddress(new byte[] { 127, 0, 0, 1 }));
        Thread thread = new Thread(this::accept, "MediaStreamServer");
        thread.setDaemon(true);
        thread.start();
    }

    /**
     * Makes the stream of an item available.
     *
     * @param name
     *            of the item: its extension is kept in the address, as players
     *            may use it to detect the format.
     * @return the address of the stream.
     */
    public String publish(IStreamSource source, String name) {
        byte[] bytes = new byte[16];
        random.nextBytes(bytes);
        String token = HexFormat.of().formatHex(bytes);
        streams.put(token, source);
        return "http://127.0.0.1:" + serverSocket.getLocalPort() + "/" + token + "/media" + getExtension(name);
    }

    /**
     * Stops serving a stream. Requests being answered are not interrupted.
     */
    public void withdraw(String url) {
        String token = getToken(url.substring(url.indexOf("//") + 2));
        if (token != null) {
            streams.remove(token);
            readErrors.remove(token);
        }
    }

    /**
     * @return the last error reading the item of a stream published, or null if
     *         there was none.
     */
    public String getReadError(String url) {
        String token = getToken(url.substring(url.indexOf("//") + 2));
        return token == null ? null : readErrors.get(token);
    }

    private void readError(String token, String request, Exception e) {
        LOGGER.warn("Error reading an item for the media player: {} {}", request, e.toString());
        readErrors.put(token, e.toString());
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
            try {
                Socket socket = serverSocket.accept();
                Thread thread = new Thread(() -> serve(socket), "MediaStreamServer-" + connections.incrementAndGet());
                thread.setDaemon(true);
                thread.start();
            } catch (IOException e) {
                if (!serverSocket.isClosed()) {
                    LOGGER.warn("Error accepting a connection of the media player", e);
                }
            }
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
        long sent = 0;
        try (socket) {
            socket.setSoTimeout(TIMEOUT);
            socket.setSendBufferSize(SEND_BUFFER);
            Request req = readRequest(socket.getInputStream());
            if (req == null) {
                return;
            }
            request = req.method() + " " + req.path();
            OutputStream out = new BufferedOutputStream(socket.getOutputStream(), 65536);
            if (!req.method().equals("GET") && !req.method().equals("HEAD")) {
                writeStatus(out, "405 Method Not Allowed", 0, null);
                return;
            }
            String token = getToken(req.path());
            IStreamSource source = token == null ? null : streams.get(token);
            if (source == null) {
                writeStatus(out, "404 Not Found", 0, null);
                return;
            }
            SeekableInputStream in;
            long size;
            try {
                in = source.getDirectInputStream();
                size = in.size();
            } catch (IOException | RuntimeException e) {
                readError(token, request, e);
                writeStatus(out, "500 Internal Server Error", 0, null);
                return;
            }
            try (in) {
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
                    header.append("Content-Range: bytes ").append(from).append('-').append(to).append('/')
                            .append(size).append("\r\n");
                }
                header.append("Cache-Control: no-store\r\n");
                header.append("Connection: close\r\n\r\n");
                out.write(header.toString().getBytes(StandardCharsets.ISO_8859_1));
                if (req.method().equals("GET") && length > 0) {
                    byte[] buffer = new byte[65536];
                    while (sent < length) {
                        int read;
                        try {
                            if (sent == 0) {
                                in.seek(from);
                            }
                            read = in.read(buffer, 0, (int) Math.min(buffer.length, length - sent));
                        } catch (IOException | RuntimeException e) {
                            // The player sees the end of the stream, and is told about it
                            readError(token, request, e);
                            break;
                        }
                        if (read < 0) {
                            break;
                        }
                        out.write(buffer, 0, read);
                        sent += read;
                    }
                }
                out.flush();
            }
        } catch (SocketTimeoutException e) {
            LOGGER.debug("Media player request timed out: {}", request);
        } catch (IOException e) {
            // Usual when the player seeks or stops: it closes the connection
            LOGGER.debug("Media player request ended: {} after {} bytes: {}", request, sent, e.toString());
        } catch (RuntimeException e) {
            LOGGER.warn("Error serving a stream to the media player: " + request, e);
        }
    }

    private static void writeStatus(OutputStream out, String status, long length, String extraHeader)
            throws IOException {
        StringBuilder header = new StringBuilder("HTTP/1.1 ").append(status).append("\r\n");
        if (extraHeader != null) {
            header.append(extraHeader).append("\r\n");
        }
        header.append("Content-Length: ").append(length).append("\r\nConnection: close\r\n\r\n");
        out.write(header.toString().getBytes(StandardCharsets.ISO_8859_1));
        out.flush();
    }

    /**
     * @return the port, for tests.
     */
    int getPort() {
        return serverSocket.getLocalPort();
    }

    void close() throws IOException {
        serverSocket.close();
    }
}
