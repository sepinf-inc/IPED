package iped.engine.task.transcript;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.apache.tika.io.TemporaryResources;
import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import iped.engine.data.Item;
import iped.engine.task.video.AudioConverter;
import iped.engine.task.video.VideoThumbsMakerTest;

/**
 * Tests the temporary WAV files made to transcribe audio.
 */
public class WavConversionTest {

    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    private final AbstractTranscriptTask task = new AbstractTranscriptTask() {
        @Override
        protected TextAndScore transcribeAudio(File tmpFile) {
            return null;
        }
    };

    @Before
    public void checkLibs() {
        try {
            AudioConverter.checkAvailable();
        } catch (IOException e) {
            Assume.assumeNoException("FFmpeg libraries not available", e);
        }
    }

    @After
    public void stopHelpers() {
        AudioConverter.shutdown();
    }

    private static String[] listWavs() {
        String[] names = new File(System.getProperty("java.io.tmpdir"))
                .list((dir, name) -> name.startsWith("iped") && name.endsWith(".wav"));
        assertNotNull(names);
        return names;
    }

    @Test
    public void testConverted() throws Exception {
        File audio = temporary.newFile("audio.aac");
        try (InputStream in = getClass().getResourceAsStream("/audio/format_change.aac")) {
            Files.write(audio.toPath(), in.readAllBytes());
        }
        File wav = task.getWavFile(audio, "audio.aac");
        try {
            // Two seconds
            assertEquals(2, (wav.length() - 44) / (double) AbstractTranscriptTask.WAV_BYTES_PER_SEC, 0.2);
        } finally {
            assertTrue(wav.delete());
        }
    }

    /**
     * The temporary copy made to read an item is deleted with it.
     */
    @Test
    public void testCopiedItem() throws Exception {
        File copy = File.createTempFile("copied", null);
        try (InputStream in = getClass().getResourceAsStream("/audio/format_change.aac");
                TemporaryResources resources = new TemporaryResources()) {
            Files.write(copy.toPath(), in.readAllBytes());
            Item item = VideoThumbsMakerTest.getCopiedItem(copy);
            assertNotNull(task.getTempFileToTranscript(item, resources));
            assertTrue(copy.exists());
            item.dispose();
            assertFalse(copy.exists());
        } finally {
            copy.delete();
        }
    }

    @Test
    public void testNotConverted() throws Exception {
        String[] before = listWavs();
        File text = temporary.newFile("text.amr");
        Files.write(text.toPath(), "no audio".getBytes(StandardCharsets.US_ASCII));
        assertNull(task.getWavFile(text, "text.amr"));
        assertArrayEquals(before, listWavs());
    }
}
