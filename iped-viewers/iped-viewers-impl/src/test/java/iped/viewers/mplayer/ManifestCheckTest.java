package iped.viewers.mplayer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import org.junit.Test;

public class ManifestCheckTest {

    private static String check(String text) throws IOException {
        return check(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String check(byte[] data) throws IOException {
        return ManifestCheck.check(new ByteArrayInputStream(data));
    }

    private static String kind(String text) throws IOException {
        String why = check(text);
        return why == null ? null : why.substring(0, why.indexOf(':'));
    }

    @Test
    public void testPlaylists() throws IOException {
        String hls = "#EXTM3U\n#EXT-X-TARGETDURATION:10\n#EXTINF:10,\nhttp://example.com/1.ts\n";
        assertEquals("M3U playlist", kind(hls));
        assertEquals("M3U playlist", kind("\uFEFF" + hls));
        assertEquals("M3U playlist", kind("#extm3u\nhttp://example.com/1.mp3\n"));
        String dash = "<?xml version=\"1.0\"?>\n<MPD xmlns=\"urn:mpeg:dash:schema:mpd:2011\""
                + " profiles=\"urn:mpeg:dash:profile:isoff-live:2011\"><BaseURL>http://example.com/</BaseURL></MPD>";
        assertEquals("DASH manifest", kind(dash));
        assertEquals("DASH manifest", kind(dash.replace("MPD", "mpd")));
        assertEquals("SDP stream description",
                kind("v=0\r\no=- 0 0 IN IP4 10.0.0.1\r\ns=x\r\nc=IN IP4 10.0.0.1\r\nm=video 5004 RTP/AVP 96\r\n"));
        assertEquals("IMF composition playlist",
                kind("<?xml version=\"1.0\"?><CompositionPlaylist xmlns=\"http://www.smpte-ra.org/schemas/2067-3/2016\">"));
        assertTrue(check(dash).contains("names other files or addresses"));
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
        assertNull(check(mp4));
        // Text after the first zero byte is not seen by the demuxers either
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(mp4);
        out.write("<MPD profiles=\"dash:profile\">".getBytes(StandardCharsets.US_ASCII));
        assertNull(check(out.toByteArray()));
        // Text without any of them, e.g. subtitles
        assertNull(check("1\n00:00:01,000 --> 00:00:02,000\nHello\n"));
        assertNull(check(new byte[0]));
    }

    @Test
    public void testLongText() throws IOException {
        byte[] text = "a".repeat(1000).getBytes(StandardCharsets.US_ASCII);
        assertEquals("Text, not audio or video", ManifestCheck.check(new ByteArrayInputStream(text), 999));
        assertNull(ManifestCheck.check(new ByteArrayInputStream(text), 1000));
    }

    /**
     * A source that gives few bytes at a time is read to its first zero byte, and
     * not further.
     */
    @Test
    public void testSlowSource() throws IOException {
        byte[] data = ("#EXTM3U\nhttp://example.com/1.ts\n").getBytes(StandardCharsets.US_ASCII);
        BytesStream slow = new BytesStream(data) {
            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                return super.read(b, off, Math.min(len, 3));
            }
        };
        assertTrue(ManifestCheck.check(slow).startsWith("M3U playlist"));
        byte[] media = { 'R', 'I', 'F', 'F', 0, 1, 2, 3 };
        BytesStream damaged = new BytesStream(media, 5);
        assertNull(ManifestCheck.check(damaged));
        assertEquals(5, damaged.position());
    }
}
