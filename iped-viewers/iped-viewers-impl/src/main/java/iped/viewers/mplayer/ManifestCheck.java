package iped.viewers.mplayer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Finds the files that name other files or addresses for the player to open:
 * playlists and descriptions of streams. The demuxers of FFmpeg that read them
 * (HLS, DASH, SDP, IMF) recognize them by the text before the first zero byte,
 * as this class does.
 * <p>
 * MPlayer is also told to let those demuxers use no protocol, but not every
 * FFmpeg obeys: the DASH demuxer of FFmpeg 4.4, which the MPlayer of Ubuntu
 * 22.04 uses, ignores the protocol whitelist. So these files are not given to
 * MPlayer at all.
 */
final class ManifestCheck {

    /**
     * Most bytes of text read, more than MPlayer reads to recognize a format. A
     * longer text is not given to MPlayer either.
     */
    static final int MAX_TEXT = 16 << 20;

    private static final int BLOCK = 16 << 10;

    private static final String UTF8_BOM = "\u00EF\u00BB\u00BF";

    private ManifestCheck() {
    }

    /**
     * Reads the beginning of a file, up to its first zero byte.
     *
     * @return why the file must not be given to MPlayer, or null.
     */
    static String check(InputStream in) throws IOException {
        return check(in, MAX_TEXT);
    }

    static String check(InputStream in, int maxText) throws IOException {
        ByteArrayOutputStream text = new ByteArrayOutputStream();
        byte[] block = new byte[BLOCK];
        while (true) {
            // What is there: a slow source is not read further than needed
            int n = in.read(block, 0, Math.min(BLOCK, maxText + 1 - text.size()));
            if (n == 0) {
                int b = in.read();
                block[0] = (byte) b;
                n = b < 0 ? -1 : 1;
            }
            if (n < 0) {
                break;
            }
            int end = 0;
            while (end < n && block[end] != 0) {
                end++;
            }
            text.write(block, 0, end);
            if (end < n) {
                break;
            }
            if (text.size() > maxText) {
                return "Text, not audio or video";
            }
        }
        String kind = getKind(text.toString(StandardCharsets.ISO_8859_1));
        return kind == null ? null : kind + ": it names other files or addresses, which are not opened";
    }

    /**
     * @param text
     *            before the first zero byte, one char per byte.
     * @return the kind of playlist or stream description, or null.
     */
    static String getKind(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        if (lower.startsWith(UTF8_BOM)) {
            lower = lower.substring(UTF8_BOM.length());
        }
        if (lower.stripLeading().startsWith("#extm3u")) {
            return "M3U playlist";
        }
        if (lower.contains("<mpd")) {
            return "DASH manifest";
        }
        if (lower.contains("<compositionplaylist")) {
            return "IMF composition playlist";
        }
        for (String line : lower.split("[\r\n]")) {
            if (line.stripLeading().startsWith("c=in ip")) {
                return "SDP stream description";
            }
        }
        return null;
    }
}
