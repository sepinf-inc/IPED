package iped.parsers.video;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

import org.apache.tika.detect.Detector;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.mp4.TikaMp4BoxHandler;
import org.apache.tika.sax.XHTMLContentHandler;

import com.drew.imaging.mp4.Mp4Handler;
import com.drew.imaging.mp4.Mp4Reader;
import com.drew.metadata.mp4.Mp4BoxHandler;
import com.drew.metadata.mp4.Mp4BoxTypes;
import com.drew.metadata.mp4.Mp4Context;
import com.drew.metadata.mp4.Mp4Directory;
import com.drew.metadata.mp4.media.Mp4SoundDirectory;
import com.drew.metadata.mp4.media.Mp4VideoDirectory;

import iped.parsers.util.IgnoreContentHandler;
import iped.utils.SimpleInputStreamFactory;

public class MP4Detector implements Detector {

    private static final long serialVersionUID = 1L;

    private static final String[] HEADERS = { "ftypmp41", "ftypmp42", "ftypiso" };

    // The "ftyp" box lists the compatible brands, usually some tens of bytes. The
    // library keeps every 4 bytes of it as a String, so a corrupted size (e.g. in a
    // partially overwritten deleted file) could exhaust the heap.
    private static final int MAX_FTYP_SIZE = 1 << 16;

    private static byte[][] headers;

    static {
        headers = new byte[HEADERS.length][];
        for (int i = 0; i < headers.length; i++) {
            headers[i] = HEADERS[i].getBytes(StandardCharsets.ISO_8859_1);
        }
    }

    @Override
    public MediaType detect(TikaInputStream tis, Metadata metadata, ParseContext context) throws IOException {

        if (tis == null) {
            return MediaType.OCTET_STREAM;
        }

        byte[] prefix = new byte[12];
        int len = tis.peek(prefix);
        if (len < prefix.length)
            return MediaType.OCTET_STREAM;

        boolean match = true;
        for (byte[] header : headers) {
            match = true;
            for (int i = 0; i < header.length; i++) {
                if (prefix[i + 4] != header[i]) {
                    match = false;
                    break;
                }
            }
            if (match) {
                break;
            }
        }
        if (!match) {
            return MediaType.OCTET_STREAM;
        }

        XHTMLContentHandler xhtml = new XHTMLContentHandler(new IgnoreContentHandler(), metadata);
        com.drew.metadata.Metadata mp4Metadata = new com.drew.metadata.Metadata();
        // the first box is the "ftyp" one, as checked above
        long ftypSize = ByteBuffer.wrap(prefix).getInt() & 0xFFFFFFFFL;
        boolean hasErrors = ftypSize > MAX_FTYP_SIZE;
        if (!hasErrors) {
            Mp4BoxHandler boxHandler = new TikaMp4BoxHandler(mp4Metadata, metadata, xhtml, context) {
                @Override
                public Mp4Handler<?> processBox(String type, byte[] payload, long boxSize, Mp4Context mp4Context)
                        throws IOException {
                    if (payload != null && payload.length > MAX_FTYP_SIZE && Mp4BoxTypes.BOX_FILE_TYPE.equals(type)) {
                        addError("File type box too large.");
                        return this;
                    }
                    return super.processBox(type, payload, boxSize, mp4Context);
                }
            };
            Mp4Reader.extract(tis, boxHandler);
        }

        boolean hasAudio = false;
        for (Mp4Directory mp4Directory : mp4Metadata.getDirectoriesOfType(Mp4Directory.class)) {
            if (mp4Directory instanceof Mp4VideoDirectory) {
                return MediaType.video("mp4");
            }
            if (mp4Directory instanceof Mp4SoundDirectory) {
                hasAudio = true;
            }
            if (!hasErrors && mp4Directory.hasErrors()) {
                hasErrors = true;
            }
        }

        if (hasErrors) {
            if (tis.getOpenContainer() instanceof SimpleInputStreamFactory) {
                try (InputStream is = new BufferedInputStream(((SimpleInputStreamFactory) tis.getOpenContainer()).getInputStream())) {
                    if (hasVideoBlock(is)) {
                        return MediaType.video("mp4");
                    }
                }
            }
        }
        if (hasAudio) {
            return MediaType.audio("mp4");
        }

        // fallback to the generic mp4 container mime
        return MediaType.application("mp4");
    }

    private static boolean hasVideoBlock(InputStream is) throws IOException {
        final byte[] buffer = new byte[4096];
        final char[] sig = "hdlrvide".toCharArray();
        final int maxGap = 32;
        final int middle = 4;

        // Matches "hdlr[0 to 32 bytes]vide"
        int match = 0;
        int gap = 0;
        while (true) {
            int n = is.read(buffer);
            if (n < 0) {
                break;
            }
            for (int i = 0; i < n; i++) {
                byte b = buffer[i];
                if (b == sig[match]) {
                    gap = 0;
                    if (++match == sig.length) {
                        return true;
                    }
                } else {
                    if (match != middle || ++gap > maxGap) {
                        match = 0;
                    }
                }
            }
        }
        return false;
    }
}
