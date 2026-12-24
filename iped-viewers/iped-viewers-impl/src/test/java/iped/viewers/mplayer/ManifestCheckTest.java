package iped.viewers.mplayer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.MessageFormat;
import java.util.Arrays;

import org.junit.Test;

import iped.viewers.localization.Messages;

public class ManifestCheckTest {

    private static final String HLS = "#EXTM3U\n#EXT-X-TARGETDURATION:10\n#EXTINF:10,\nhttp://example.com/1.ts\n";

    private static final String DASH = "<?xml version=\"1.0\"?>\n<MPD xmlns=\"urn:mpeg:dash:schema:mpd:2011\""
            + " profiles=\"urn:mpeg:dash:profile:isoff-live:2011\"><BaseURL>http://example.com/</BaseURL></MPD>";

    private static final String SDP = "v=0\r\no=- 0 0 IN IP4 10.0.0.1\r\ns=x\r\nc=IN IP4 10.0.0.1\r\n"
            + "m=video 5004 RTP/AVP 96\r\n";

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] join(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.writeBytes(part);
        }
        return out.toByteArray();
    }

    /**
     * @return an ID3 tag with other bytes than zeros in it if they are given.
     */
    private static byte[] id3(int length, int version, int flags, byte content) {
        byte[] tag = new byte[10 + length + ((flags & 0x10) != 0 ? 10 : 0)];
        Arrays.fill(tag, content);
        byte[] header = { 'I', 'D', '3', (byte) version, 0, (byte) flags, (byte) (length >> 21 & 127),
                (byte) (length >> 14 & 127), (byte) (length >> 7 & 127), (byte) (length & 127) };
        if (content != 0) {
            // Without zero bytes: these lengths have none
            header[4] = 1;
        }
        System.arraycopy(header, 0, tag, 0, header.length);
        return tag;
    }

    /**
     * @return why a file is refused, or null.
     */
    private static String check(BytesStream in) throws IOException {
        return ManifestCheck.read(in).refused();
    }

    /**
     * @return the kind of a file that is refused, or null; the same if it can be
     *         read just a few bytes at a time.
     */
    private static String kind(byte[] data) throws IOException {
        String why = check(new BytesStream(data));
        assertEquals(why, check(new BytesStream(data) {
            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                return super.read(b, off, Math.min(len, 7));
            }
        }));
        if (why == null) {
            return null;
        }
        String[] message = Messages.getString("MediaPlayer.RefersToOthers").split("\\{0\\}", -1);
        assertTrue(why, why.startsWith(message[0]) && why.endsWith(message[1]));
        return why.substring(message[0].length(), why.length() - message[1].length());
    }

    private static String kind(String text) throws IOException {
        return kind(bytes(text));
    }

    @Test
    public void testPlaylists() throws IOException {
        assertEquals("M3U playlist", kind(HLS));
        assertEquals("M3U playlist", kind("\uFEFF" + HLS));
        assertEquals("M3U playlist", kind("#extm3u\nhttp://example.com/1.mp3\n"));
        assertEquals("DASH manifest", kind(DASH));
        assertEquals("DASH manifest", kind(DASH.replace("MPD", "mpd")));
        assertEquals("SDP stream description", kind(SDP));
        assertEquals("IMF composition playlist",
                kind("<?xml version=\"1.0\"?>"
                        + "<CompositionPlaylist xmlns=\"http://www.smpte-ra.org/schemas/2067-3/2016\">"));
        assertEquals("FFmpeg concat list", kind("ffconcat version 1.0\nfile http://example.com/1.mp4\n"));
        assertEquals("VobSub index", kind("# VobSub index file, v7 (do not modify this line!)\n"));
        assertEquals(MessageFormat.format(Messages.getString("MediaPlayer.RefersToOthers"), "DASH manifest"),
                check(new BytesStream(bytes(DASH))));
    }

    /**
     * FFmpeg recognizes the format of what comes after an ID3 tag, also in files
     * that are not music.
     */
    @Test
    public void testManifestAfterId3() throws IOException {
        byte zero = 0;
        assertEquals("DASH manifest", kind(join(id3(0, 4, 0, zero), bytes(DASH))));
        assertEquals("M3U playlist", kind(join(id3(100, 3, 0, zero), bytes(HLS))));
        assertEquals("SDP stream description", kind(join(id3(100, 4, 0x10, zero), bytes(SDP))));
        // Longer than what is read at once, and up to the end of it
        assertEquals("DASH manifest", kind(join(id3(100000, 4, 0, zero), bytes(DASH))));
        assertEquals("DASH manifest", kind(join(id3((16 << 10) - 10, 4, 0, zero), bytes(DASH))));
        assertEquals("DASH manifest", kind(join(id3(100, 4, 0, zero), id3(3, 4, 0, zero), bytes(DASH))));
        // Without a zero byte in the tag: one text for this class
        assertEquals("M3U playlist",
                kind(join(id3((1 << 21) + (1 << 14) + (1 << 7) + 1, 4, 1, (byte) 'x'), bytes(HLS))));
        // A tag that is longer than the file is not skipped
        byte[] cut = Arrays.copyOf(id3((127 << 21) + (1 << 14) + (1 << 7) + 1, 4, 1, (byte) 'x'), 1000);
        assertEquals("DASH manifest", kind(join(cut, bytes(DASH))));
    }

    @Test
    public void testMusicWithId3() throws IOException {
        byte[] frames = { (byte) 0xff, (byte) 0xfb, (byte) 0x90, 0x64, 0, 0, 0, 0 };
        assertNull(kind(join(id3(5000, 3, 0, (byte) 0), frames)));
        assertNull(kind(id3(5000, 3, 0, (byte) 0)));
        assertNull(kind("ID3"));
        // Not a tag: its length has more than 7 bits per byte
        assertNull(kind(
                new byte[] { 'I', 'D', '3', 4, 0, 0, 0, 0, 0, (byte) 0x80, '#', 'E', 'X', 'T', 'M', '3', 'U' }));
        // A picture that is not needed may be unreadable
        byte[] music = join(id3(50000, 3, 0, (byte) 0), frames);
        BytesStream damaged = new BytesStream(music) {
            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                if (position() >= 16 << 10 && position() < 50010) {
                    throw new IOException("Bad sector");
                }
                return super.read(b, off, Math.min(len, 16 << 10));
            }
        };
        assertNull(check(damaged));
    }

    /**
     * MPlayer reads up to 2 MB to recognize a format.
     */
    @Test
    public void testManifestAfterLongComment() throws IOException {
        String comment = "<!--" + "x".repeat(3 << 20) + "-->";
        assertEquals("DASH manifest", kind("<?xml version=\"1.0\"?>" + comment + "<MPD profiles=\"dash:profile\">"));
    }

    @Test
    public void testMedia() throws IOException {
        // The start of an MP4: a zero byte first
        byte[] mp4 = { 0, 0, 0, 0x18, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm', 0, 0, 2, 0 };
        assertNull(kind(mp4));
        // Text after the first zero byte is not seen by the demuxers either
        assertNull(kind(join(mp4, bytes("<MPD profiles=\"dash:profile\">"))));
        // Text without any of them, e.g. subtitles
        assertNull(kind("1\n00:00:01,000 --> 00:00:02,000\nHello\n"));
        assertNull(kind(new byte[0]));
    }

    @Test
    public void testLongText() throws IOException {
        byte[] text = bytes("a".repeat(1000));
        assertEquals(Messages.getString("MediaPlayer.OnlyText"),
                ManifestCheck.read(new BytesStream(text), 999).refused());
        assertNull(ManifestCheck.read(new BytesStream(text), 1000).refused());
    }

    /**
     * A source that gives few bytes at a time is read to its first zero byte, and
     * not further.
     */
    @Test
    public void testSlowSource() throws IOException {
        byte[] media = { 'R', 'I', 'F', 'F', 0, 1, 2, 3 };
        BytesStream damaged = new BytesStream(media, 5);
        assertNull(check(damaged));
        assertEquals(5, damaged.position());
    }

    private static byte[] transportStream(int packet, int packets) {
        byte[] data = new byte[packet * packets];
        for (int i = 0; i < data.length; i++) {
            // No other byte is that of the start of a packet
            data[i] = (byte) (i % 0x47);
        }
        for (int i = 0; i < packets; i++) {
            data[i * packet + (packet == 192 ? 4 : 0)] = 0x47;
        }
        return data;
    }

    @Test
    public void testTransportStream() throws IOException {
        for (int packet : new int[] { 188, 192, 204 }) {
            byte[] data = transportStream(packet, 100);
            assertTrue(ManifestCheck.read(new BytesStream(data)).transportStream());
            assertNull(ManifestCheck.read(new BytesStream(data)).refused());
            // Read a few bytes at a time
            assertTrue(ManifestCheck.read(new BytesStream(data) {
                @Override
                public int read(byte[] b, int off, int len) throws IOException {
                    return super.read(b, off, Math.min(len, 3));
                }
            }).transportStream());
            // Cut in the middle of a packet
            assertTrue(ManifestCheck.read(new BytesStream(Arrays.copyOfRange(data, 100, data.length)))
                    .transportStream());
            // One of the first packets does not start as it should, or there are few
            data[5 * packet + (packet == 192 ? 4 : 0)] = 0x46;
            assertFalse(ManifestCheck.read(new BytesStream(data)).transportStream());
            assertFalse(ManifestCheck.read(new BytesStream(transportStream(packet, 9))).transportStream());
        }
        assertFalse(ManifestCheck.read(new BytesStream(new byte[100000])).transportStream());
        assertFalse(ManifestCheck.read(new BytesStream(new byte[] { 0x47 })).transportStream());
        // It can't be read further: told when MPlayer reads it
        assertFalse(ManifestCheck.read(new BytesStream(transportStream(188, 100), 500)).transportStream());
    }

    @Test
    public void testProgramStream() throws IOException {
        byte[] pack = new byte[4096];
        System.arraycopy(new byte[] { 0, 0, 1, (byte) 0xBA, 0x44 }, 0, pack, 0, 5);
        assertTrue(ManifestCheck.read(new BytesStream(pack)).programStream());
        assertFalse(ManifestCheck.read(new BytesStream(pack)).transportStream());
        // MPEG-1, and a file cut before it
        byte[] cut = new byte[4096];
        System.arraycopy(new byte[] { 0, 0, 1, (byte) 0xBA, 0x21 }, 0, cut, 700, 5);
        assertTrue(ManifestCheck.read(new BytesStream(cut)).programStream());
        // Not a pack, and a raw video stream
        pack[4] = 0;
        assertFalse(ManifestCheck.read(new BytesStream(pack)).programStream());
        pack[3] = (byte) 0xB3;
        assertFalse(ManifestCheck.read(new BytesStream(pack)).programStream());
        assertFalse(ManifestCheck.read(new BytesStream(new byte[] { 0, 0, 1, (byte) 0xBA })).programStream());
    }

    /**
     * Raw video streams are not program streams, which have the same start codes: an
     * index is made for them, and seeks just go to key frames then.
     */
    @Test
    public void testRawVideo() throws IOException {
        byte[][] streams = { RawVideoWriter.h264(3, 5),
                new RawVideoWriter().hevcSequence().hevcPicture().hevcSlice(19, true, 0, 300).toBytes(),
                new RawVideoWriter().mpegSequence(4, false, false).mpegGroup().mpegPicture(1, 0, 0, false, 400).toBytes(),
                new RawVideoWriter().mpegSequence(3, true, false).mpegGroup().mpegPicture(1, 0, 3, false, 400).toBytes(),
                new RawVideoWriter().mpeg4Layer(25, 0).mpeg4Frame(0, 0, 0, 5, 300).toBytes(),
                new RawVideoWriter().h263Frame(true, 0, 300).toBytes() };
        for (byte[] stream : streams) {
            ManifestCheck.Start start = ManifestCheck.read(new BytesStream(stream));
            assertNull(start.refused());
            assertFalse(start.programStream());
            assertFalse(start.transportStream());
            assertNotNull(RawVideoParser.detect(stream, stream.length, true));
        }
        // Nor is there an index for a program stream
        byte[] pack = new RawVideoWriter().raw(0, 0, 1, 0xBA, 0x44, 0, 4, 0, 4, 1, 0, 0, 3, 0xF8)
                .mpegSequence(3, true, false).mpegGroup().mpegPicture(1, 0, 3, false, 400).toBytes();
        assertTrue(ManifestCheck.read(new BytesStream(pack)).programStream());
        assertNull(RawVideoParser.detect(pack, pack.length, true));
    }
}
