package iped.viewers.mplayer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.MessageFormat;
import java.util.Locale;

import iped.io.SeekableInputStream;
import iped.viewers.localization.Messages;

/**
 * Reads the beginning of a file before MPlayer gets it, to find those that name
 * other files or addresses for the player to open: playlists and descriptions
 * of streams. The demuxers of FFmpeg that read them (HLS, DASH, SDP, IMF,
 * concat, VobSub) recognize them by the text before the first zero byte, as
 * this class does, also after an ID3 tag, which FFmpeg skips.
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

    private static final int ID3_HEADER = 10;

    /**
     * Most ID3 tags skipped. FFmpeg skips one to recognize a format.
     */
    private static final int MAX_ID3_TAGS = 16;

    /**
     * Sizes of the packets of MPEG transport streams: as they are transmitted, with
     * a time before each one (AVCHD, Blu-ray), and with correction data after it.
     */
    private static final int[] TS_PACKETS = { 188, 192, 204 };

    private static final int TS_SYNC = 0x47;

    /**
     * Packets that must be right for a file to be taken as a transport stream, and
     * bytes that have as many of any size, after a part of one.
     */
    private static final int MIN_TS_PACKETS = 10;
    private static final int TS_START = (MIN_TS_PACKETS + 1) * 204;

    /**
     * Last byte of the code with which the packs of MPEG program streams start.
     */
    private static final byte PACK_START = (byte) 0xBA;

    /**
     * What the beginning of a file tells.
     *
     * @param refused
     *            why it must not be given to MPlayer, or null.
     * @param transportStream
     *            if it is an MPEG transport stream, as those of digital TV, AVCHD
     *            cameras and many recorders. Options that just the demuxer of these
     *            files knows can be given for it: MPlayer does not open other files
     *            with them ("Unknown option").
     * @param programStream
     *            if it is an MPEG program stream, as those of DVD. As in transport
     *            streams, there is no list of its key frames: seeks may go to any
     *            packet.
     */
    record Start(String refused, boolean transportStream, boolean programStream) {
    }

    private ManifestCheck() {
    }

    /**
     * Reads the beginning of a file, up to its first zero byte and to the one after
     * its ID3 tags.
     */
    static Start read(SeekableInputStream in) throws IOException {
        return read(in, MAX_TEXT);
    }

    static Start read(SeekableInputStream in, int maxText) throws IOException {
        Input input = new Input(in);
        boolean transportStream = input.startsTransportStream();
        boolean programStream = !transportStream && input.startsProgramStream();
        for (int tags = 0; tags <= MAX_ID3_TAGS; tags++) {
            int tag = input.getId3Length();
            String text = input.readText(maxText);
            if (text == null) {
                return new Start(Messages.getString("MediaPlayer.OnlyText"), false, false);
            }
            String kind = getKind(text);
            if (kind == null && tag > 0 && tag < text.length()) {
                // No zero byte in the tag nor just after it
                kind = getKind(text.substring(tag));
            }
            if (kind != null) {
                return new Start(MessageFormat.format(Messages.getString("MediaPlayer.RefersToOthers"), kind), false,
                        false);
            }
            if (tag <= text.length()) {
                break;
            }
            input.skip(tag - text.length());
        }
        return new Start(null, transportStream, programStream);
    }

    /**
     * What is read of a file. A slow one is not read further than needed, and what
     * is not needed may be unreadable.
     */
    private static final class Input {

        private final SeekableInputStream in;
        private final byte[] block = new byte[BLOCK];
        // What was read and not used yet is between them
        private int from;
        private int to;

        Input(SeekableInputStream in) {
            this.in = in;
        }

        /**
         * Reads what is there, at least one byte.
         *
         * @return false at the end of the file.
         */
        private boolean readMore() throws IOException {
            if (from == to) {
                from = to = 0;
            } else if (to == block.length) {
                System.arraycopy(block, from, block, 0, to - from);
                to -= from;
                from = 0;
            }
            int n = in.read(block, to, block.length - to);
            if (n == 0) {
                int b = in.read();
                block[to] = (byte) b;
                n = b < 0 ? -1 : 1;
            }
            to += Math.max(0, n);
            return n > 0;
        }

        /**
         * @return if the file, of which nothing was used yet, is a transport stream.
         */
        boolean startsTransportStream() throws IOException {
            boolean more = readMore();
            try {
                // The first packet starts there, or after its time, unless the file was cut
                while (more && to < TS_START && (block[0] == TS_SYNC || to < 5 || block[4] == TS_SYNC)) {
                    more = readMore();
                }
            } catch (IOException e) {
                // It is told when it is needed
                return false;
            }
            return isTransportStream(block, to);
        }

        /**
         * @return if a pack of a program stream starts in what was read of the file, of
         *         which nothing was used yet. It may have been cut before it.
         */
        boolean startsProgramStream() {
            for (int i = 0; i + 4 < to; i++) {
                if (block[i] == 0 && block[i + 1] == 0 && block[i + 2] == 1 && block[i + 3] == PACK_START) {
                    // Of MPEG-2 or MPEG-1
                    return (block[i + 4] & 0xC0) == 0x40 || (block[i + 4] & 0xF0) == 0x20;
                }
            }
            return false;
        }

        /**
         * @return the length of the ID3 tag that starts there, or 0 if none does.
         */
        int getId3Length() throws IOException {
            boolean more = true;
            while (more && to - from < ID3_HEADER && isId3()) {
                more = readMore();
            }
            if (to - from < ID3_HEADER || !isId3()) {
                return 0;
            }
            int length = 0;
            for (int i = 6; i < ID3_HEADER; i++) {
                length = length << 7 | block[from + i];
            }
            boolean footer = (block[from + 5] & 0x10) != 0;
            return ID3_HEADER + length + (footer ? ID3_HEADER : 0);
        }

        /**
         * @return if an ID3 tag starts there, as far as its header was read: "ID3", two
         *         bytes of its version, one of flags, and its length in 4 of 7 bits.
         */
        private boolean isId3() {
            for (int i = 0; i < Math.min(to - from, ID3_HEADER); i++) {
                int b = block[from + i] & 0xff;
                if (i < 3 && b != "ID3".charAt(i) || (i == 3 || i == 4) && b == 0xff || i > 5 && b > 0x7f) {
                    return false;
                }
            }
            return true;
        }

        /**
         * Reads up to a zero byte, or to the end of the file.
         *
         * @return one char per byte, or null if there are more than those.
         */
        String readText(int most) throws IOException {
            ByteArrayOutputStream text = new ByteArrayOutputStream();
            do {
                int end = from;
                while (end < to && block[end] != 0) {
                    end++;
                }
                text.write(block, from, end - from);
                from = end;
                if (text.size() > most) {
                    return null;
                }
            } while (from == to && readMore());
            return text.toString(StandardCharsets.ISO_8859_1);
        }

        void skip(long bytes) throws IOException {
            long more = bytes - (to - from);
            if (more > 0) {
                // The pictures in the tags of music may have some MB
                in.seek(Math.min(in.size(), in.position() + more));
                from = to = 0;
            } else {
                from += (int) bytes;
            }
        }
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
        lower = lower.stripLeading();
        if (lower.startsWith("#extm3u")) {
            return "M3U playlist";
        }
        if (lower.startsWith("ffconcat")) {
            return "FFmpeg concat list";
        }
        if (lower.startsWith("# vobsub index")) {
            return "VobSub index";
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

    /**
     * @param b
     *            the first bytes of a file.
     * @return if they are packets of an MPEG transport stream, after a part of one
     *         if it was cut there.
     */
    private static boolean isTransportStream(byte[] b, int length) {
        for (int packet : TS_PACKETS) {
            for (int start = 0; start < packet && start + packet * MIN_TS_PACKETS <= length; start++) {
                int packets = 0;
                while (packets < MIN_TS_PACKETS && b[start + packets * packet] == TS_SYNC) {
                    packets++;
                }
                if (packets == MIN_TS_PACKETS) {
                    return true;
                }
            }
        }
        return false;
    }
}
