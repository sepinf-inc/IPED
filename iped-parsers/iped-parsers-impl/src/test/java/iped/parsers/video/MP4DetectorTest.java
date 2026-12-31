package iped.parsers.video;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.ParseContext;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import iped.utils.SimpleInputStreamFactory;

public class MP4DetectorTest {

    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    // A video with 8 MB of media data before its index (moov)
    private File getVideo() throws IOException {
        byte[] video = MP4ParserTest.withBigMediaData(MP4ParserTest.getBytes("test-files/test_videoMp4.mp4"));
        File file = temporary.newFile("video.mp4");
        Files.write(file.toPath(), video);
        return file;
    }

    private static MediaType detect(TikaInputStream tis) throws IOException {
        return new MP4Detector().detect(tis, new Metadata(), new ParseContext());
    }

    /**
     * An item that is not a file, e.g. in a disk image, as SignatureTask gives it:
     * its boxes are read from its own stream, the open container, which skips the
     * media data by seeking. The stream given is left at its start, for the next
     * detectors.
     */
    @Test
    public void testItem() throws IOException {
        File file = getVideo();
        byte[] video = Files.readAllBytes(file.toPath());
        try (MP4ParserTest.CountingStream itemStream = new MP4ParserTest.CountingStream(file);
                TikaInputStream tis = TikaInputStream.get(new ByteArrayInputStream(video))) {
            tis.setOpenContainer(new SimpleInputStreamFactory() {
                @Override
                public InputStream getInputStream() {
                    return itemStream;
                }
            });
            assertEquals(MediaType.video("mp4"), detect(tis));
            assertTrue(itemStream.read + " of " + video.length, itemStream.read > 0 && itemStream.read < 1 << 20);
            assertFalse(tis.hasFile());
            assertEquals(0, tis.getPosition());
        }
    }

    /**
     * A file is read from its path, which also skips the media data by seeking.
     */
    @Test
    public void testFile() throws IOException {
        try (TikaInputStream tis = TikaInputStream.get(getVideo().toPath())) {
            assertEquals(MediaType.video("mp4"), detect(tis));
            assertEquals(0, tis.getPosition());
        }
    }

    /**
     * Without the item, the stream given is read, with the same result.
     */
    @Test
    public void testStream() throws IOException {
        byte[] video = Files.readAllBytes(getVideo().toPath());
        try (TikaInputStream tis = TikaInputStream.get(new ByteArrayInputStream(video))) {
            assertEquals(MediaType.video("mp4"), detect(tis));
            assertFalse(tis.hasFile());
        }
    }

    @Test
    public void testNotMp4() throws IOException {
        byte[] bytes = "\0\0\0\u0018ftypqt  not an MP4 file".getBytes(StandardCharsets.ISO_8859_1);
        try (TikaInputStream tis = TikaInputStream.get(new ByteArrayInputStream(bytes))) {
            assertEquals(MediaType.OCTET_STREAM, detect(tis));
            assertEquals(0, tis.getPosition());
        }
    }
}
