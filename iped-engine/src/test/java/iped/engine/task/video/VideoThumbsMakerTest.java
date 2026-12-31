package iped.engine.task.video;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.List;

import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;

import iped.engine.config.VideoThumbsConfig;
import iped.engine.data.Item;
import iped.io.SeekableInputStream;
import iped.utils.SeekableFileInputStream;
import iped.utils.SeekableInputStreamFactory;

public class VideoThumbsMakerTest {

    @Before
    public void checkLibs() {
        try {
            FFmpegHelper.checkAvailable();
        } catch (IOException e) {
            Assume.assumeNoException("FFmpeg libraries not available", e);
        }
    }

    @After
    public void stopHelpers() {
        FFmpegHelper.shutdown();
    }

    /**
     * @return an item read from a temporary copy, as the big ones of UFDR files.
     */
    public static Item getCopiedItem(File copy) {
        Item item = new Item();
        item.setName("copied");
        item.setPath("phone.ufdr/copied");
        item.setLength(copy.length());
        item.setIdInDataSource("copied");
        item.setInputStreamFactory(new SeekableInputStreamFactory(null) {
            @Override
            public SeekableInputStream getSeekableInputStream(String identifier) throws IOException {
                return new SeekableFileInputStream(copy);
            }
        });
        return item;
    }

    /**
     * The temporary copy made to read an item is deleted with it.
     */
    @Test
    public void testCopiedItem() throws Exception {
        File copy = File.createTempFile("copied", null);
        try {
            try (InputStream in = getClass().getResourceAsStream("/video/colors.mp4")) {
                Files.write(copy.toPath(), in.readAllBytes());
            }
            Item item = getCopiedItem(copy);
            List<VideoThumbsOutputConfig> outputs = List
                    .of(new VideoThumbsOutputConfig(null, new VideoThumbsConfig(), 2));
            assertTrue(new VideoThumbsMaker().createThumbs(item, outputs).isSuccess());
            assertTrue(copy.exists());
            item.dispose();
            assertFalse(copy.exists());
        } finally {
            copy.delete();
        }
    }
}
