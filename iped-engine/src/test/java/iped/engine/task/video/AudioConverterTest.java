package iped.engine.task.video;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.IntPredicate;
import java.util.function.IntToDoubleFunction;
import java.util.stream.IntStream;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;

import org.junit.AfterClass;
import org.junit.Assume;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import iped.configuration.IConfigurationDirectory;
import iped.engine.io.TimeoutException;
import iped.io.SeekableInputStream;
import iped.utils.SeekableFileInputStream;

/**
 * Tests the conversion of audio to the WAV files that are transcribed, with
 * tones: which ones are in the result tells what became of each channel.
 */
public class AudioConverterTest {

    private static final int RATE = 16000;
    private static final int TIMEOUT = 60000;
    private static final double LEVEL = 0.3;

    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    private final AudioConverter converter = new AudioConverter();

    @BeforeClass
    public static void checkLibs() {
        Assume.assumeTrue("FFmpeg libraries not available", FFmpegLibs.isAvailable());
    }

    @AfterClass
    public static void stopHelpers() {
        AudioConverter.shutdown();
    }

    /**
     * @param channels
     *            the sample of each channel at a time, from -1 to 1, by its number.
     * @return a WAV file with a second of them.
     */
    static byte[] wav(int rate, IntToDoubleFunction... channels) {
        return wav(rate, channels, 1);
    }

    private static byte[] wav(int rate, IntToDoubleFunction[] channels, int seconds) {
        int size = seconds * rate * channels.length * 2;
        ByteBuffer wav = ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN);
        wav.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + size);
        wav.put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16).putShort((short) 1);
        wav.putShort((short) channels.length).putInt(rate).putInt(rate * channels.length * 2);
        wav.putShort((short) (channels.length * 2)).putShort((short) 16);
        wav.put("data".getBytes(StandardCharsets.US_ASCII)).putInt(size);
        for (int i = 0; i < seconds * rate; i++) {
            for (IntToDoubleFunction channel : channels) {
                wav.putShort((short) Math.round(channel.applyAsDouble(i) * Short.MAX_VALUE));
            }
        }
        return wav.array();
    }

    static IntToDoubleFunction tone(int frequency, int rate, double level) {
        return i -> level * Math.sin(2 * Math.PI * frequency * i / rate);
    }

    private File write(String name, byte[] content) throws IOException {
        File file = new File(temporary.getRoot(), name);
        Files.write(file.toPath(), content);
        return file;
    }

    private File getResource(String name) throws IOException {
        try (InputStream in = getClass().getResourceAsStream(name)) {
            return write(new File(name).getName(), in.readAllBytes());
        }
    }

    private File newOutput() throws IOException {
        return temporary.newFile();
    }

    /**
     * @return the samples of a WAV file as the transcription needs it.
     */
    private static short[] read(File wav) throws Exception {
        try (AudioInputStream in = AudioSystem.getAudioInputStream(wav)) {
            AudioFormat format = in.getFormat();
            assertEquals(AudioFormat.Encoding.PCM_SIGNED, format.getEncoding());
            assertEquals(1, format.getChannels());
            assertEquals(16, format.getSampleSizeInBits());
            assertEquals(RATE, format.getSampleRate(), 0);
            assertFalse(format.isBigEndian());
            byte[] bytes = in.readAllBytes();
            assertEquals(in.getFrameLength() * 2, bytes.length);
            assertEquals(wav.length(), bytes.length + 44);
            short[] samples = new short[bytes.length / 2];
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples);
            return samples;
        }
    }

    private short[] convert(File audio) throws Exception {
        File wav = newOutput();
        assertTrue(converter.toWav(audio, wav, TIMEOUT));
        return read(wav);
    }

    /**
     * @return how loud a tone is, from 0 to 1, in half a second of the samples.
     */
    private static double level(short[] samples, double startSeconds, int frequency) {
        int start = (int) (startSeconds * RATE);
        int count = RATE / 2;
        double sin = 0;
        double cos = 0;
        for (int i = 0; i < count; i++) {
            double angle = 2 * Math.PI * frequency * i / RATE;
            sin += samples[start + i] * Math.sin(angle);
            cos += samples[start + i] * Math.cos(angle);
        }
        return 2 * Math.hypot(sin, cos) / count / Short.MAX_VALUE;
    }

    private static void assertLevel(double expected, short[] samples, int frequency) {
        assertEquals(frequency + " Hz", expected, level(samples, 0.25, frequency), 0.01);
    }

    @Test
    public void testMono() throws Exception {
        short[] samples = convert(write("mono.wav", wav(8000, tone(300, 8000, LEVEL))));
        assertEquals(RATE, samples.length);
        assertLevel(LEVEL, samples, 300);
        assertLevel(0, samples, 500);
    }

    @Test
    public void testStereo() throws Exception {
        short[] samples = convert(write("a call.wav", wav(44100, tone(300, 44100, LEVEL), tone(500, 44100, LEVEL))));
        assertEquals(RATE, samples.length, 1);
        assertLevel(LEVEL / 2, samples, 300);
        assertLevel(LEVEL / 2, samples, 500);
    }

    @Test
    public void testOneChannelSilent() throws Exception {
        short[] samples = convert(write("right.wav", wav(16000, i -> 0, tone(500, 16000, LEVEL))));
        assertLevel(LEVEL / 2, samples, 500);
    }

    /**
     * Their mix would be silence.
     */
    @Test
    public void testOppositeChannels() throws Exception {
        short[] samples = convert(
                write("opposite.wav", wav(16000, tone(500, 16000, LEVEL), tone(500, 16000, -LEVEL * 0.9))));
        assertEquals(RATE, samples.length);
        assertLevel(LEVEL * 0.95, samples, 500);
    }

    /**
     * Just some of the recording: a noise, which is not the same in both channels,
     * or damage does not matter for the rest of it.
     */
    @Test
    public void testPartlyOppositeChannels() throws Exception {
        IntToDoubleFunction tone = tone(500, RATE, LEVEL);
        Random random = new Random(1);
        IntPredicate noise = i -> i >= 4000 && i < 4500;
        IntPredicate alike = i -> i >= 9000 && i < 13000;
        short[] samples = convert(write("partly.wav",
                wav(RATE, i -> noise.test(i) ? random.nextDouble() : tone.applyAsDouble(i),
                        i -> noise.test(i) ? random.nextDouble() : (alike.test(i) ? 1 : -1) * tone.applyAsDouble(i))));
        // Where it changes, up to 0.1 s may be lost
        for (int[] range : new int[][] { { 100, 3200 }, { 4900, 9000 }, { 9700, 12800 }, { 14500, RATE } }) {
            for (int i = range[0]; i < range[1]; i++) {
                assertEquals("Sample " + i, tone.applyAsDouble(i) * Short.MAX_VALUE, samples[i], 2);
            }
        }
    }

    /**
     * Samples that are not numbers, in one channel of a damaged recording, do not
     * silence the other one.
     */
    @Test
    public void testNotNumbers() throws Exception {
        ByteBuffer wav = ByteBuffer.allocate(44 + RATE * 8).order(ByteOrder.LITTLE_ENDIAN);
        wav.put(wav(RATE, i -> 0, i -> 0), 0, 44);
        // 32 bits floating point
        wav.putInt(4, 36 + RATE * 8).putShort(20, (short) 3).putInt(28, RATE * 8).putShort(32, (short) 8);
        wav.putShort(34, (short) 32).putInt(40, RATE * 8);
        IntToDoubleFunction left = tone(300, RATE, LEVEL);
        IntToDoubleFunction right = tone(500, RATE, LEVEL);
        for (int i = 0; i < RATE; i++) {
            wav.putFloat((float) left.applyAsDouble(i)).putFloat(i == 100 ? Float.NaN : (float) right.applyAsDouble(i));
        }
        short[] samples = convert(write("float.wav", wav.array()));
        assertLevel(LEVEL / 2, samples, 300);
        assertLevel(LEVEL / 2, samples, 500);
    }

    @Test
    public void testSilence() throws Exception {
        assertEquals(RATE, convert(write("silence.wav", wav(16000, i -> 0, i -> 0))).length);
    }

    /**
     * The file does not tell which channels they are: 6 may be those of a cinema or
     * just microphones, and there are no usual ones when there are 11.
     */
    @Test
    public void testManyChannels() throws Exception {
        for (int count : new int[] { 3, 6, 11 }) {
            IntToDoubleFunction[] channels = new IntToDoubleFunction[count];
            for (int i = 0; i < count; i++) {
                channels[i] = tone(300 + 100 * i, 16000, 0.9);
            }
            short[] samples = convert(write(count + ".wav", wav(16000, channels)));
            for (int i = 0; i < count; i++) {
                assertLevel(0.9 / count, samples, 300 + 100 * i);
            }
        }
    }

    /**
     * As those of a microphone for sound from all around, with a voice behind it: the
     * mix of all of them is silence.
     */
    @Test
    public void testManyOppositeChannels() throws Exception {
        IntToDoubleFunction tone = tone(300, RATE, LEVEL);
        IntToDoubleFunction other = tone(500, RATE, LEVEL);
        short[] samples = convert(write("opposite4.wav", wav(RATE, tone, i -> 0, i -> -tone.applyAsDouble(i), i -> 0)));
        assertLevel(LEVEL, samples, 300);

        // Just in the second half: the first one is mixed
        samples = convert(write("partly4.wav", wav(RATE, new IntToDoubleFunction[] { tone,
                i -> i < RATE ? other.applyAsDouble(i) : 0, i -> i < RATE ? 0 : -tone.applyAsDouble(i), i -> 0 }, 2)));
        assertEquals(LEVEL / 4, level(samples, 0.25, 300), 0.01);
        assertEquals(LEVEL / 4, level(samples, 0.25, 500), 0.01);
        assertEquals(LEVEL, level(samples, 1.25, 300), 0.01);
    }

    /**
     * A file that has two channels called left, and two called right: FFmpeg uses just
     * the first ones.
     */
    @Test
    public void testRepeatedChannelNames() throws Exception {
        short[] samples = convert(write("repeated.caf", getRepeatedChannels()));
        assertLevel(LEVEL / 4, samples, 300);
        assertLevel(LEVEL / 4, samples, 500);
    }

    /**
     * @return a second of a CAF file with 4 channels, called left, right, left and
     *         right. The first two are silent, the others have 300 and 500 Hz.
     */
    static byte[] getRepeatedChannels() {
        IntToDoubleFunction[] channels = { i -> 0, i -> 0, tone(300, RATE, LEVEL), tone(500, RATE, LEVEL) };
        ByteBuffer caf = ByteBuffer.allocate(200 + RATE * 8);
        caf.put("caff".getBytes(StandardCharsets.US_ASCII)).putInt(0x10000);
        caf.put("desc".getBytes(StandardCharsets.US_ASCII)).putLong(32).putDouble(RATE);
        caf.put("lpcm".getBytes(StandardCharsets.US_ASCII)).putInt(0).putInt(8).putInt(1).putInt(4).putInt(16);
        caf.put("chan".getBytes(StandardCharsets.US_ASCII)).putLong(12 + 4 * 20).putInt(0).putInt(0).putInt(4);
        for (int i = 0; i < 4; i++) {
            // Left or right, without a position
            caf.putInt(i % 2 + 1).putInt(0).putFloat(0).putFloat(0).putFloat(0);
        }
        caf.put("data".getBytes(StandardCharsets.US_ASCII)).putLong(4 + RATE * 8).putInt(0);
        for (int i = 0; i < RATE; i++) {
            for (IntToDoubleFunction channel : channels) {
                caf.putShort((short) Math.round(channel.applyAsDouble(i) * Short.MAX_VALUE));
            }
        }
        return Arrays.copyOf(caf.array(), caf.position());
    }

    @Test
    public void testRepeatedNames() {
        assertTrue(FFmpegAudio.hasRepeatedNames("4 channels (FL+FR+FL+FR)"));
        assertFalse(FFmpegAudio.hasRepeatedNames("4 channels (FL+FR+BL+BR)"));
        assertFalse(FFmpegAudio.hasRepeatedNames("5.1(side)"));
        assertFalse(FFmpegAudio.hasRepeatedNames("stereo"));
        assertFalse(FFmpegAudio.hasRepeatedNames("4C"));
    }

    /**
     * One second of 300 Hz in one channel at 22050 Hz, then one of 500 Hz in two
     * channels at 44100 Hz.
     */
    @Test
    public void testFormatChange() throws Exception {
        short[] samples = convert(getResource("/audio/format_change.aac"));
        assertEquals(2 * RATE, samples.length, RATE / 5);
        assertTrue(level(samples, 0.25, 300) > 0.05);
        assertEquals(0, level(samples, 0.25, 500), 0.005);
        assertTrue(level(samples, 1.25, 500) > 0.05);
        assertEquals(0, level(samples, 1.25, 300), 0.005);
    }

    /**
     * The same sound all the time: it does not start with a loud noise.
     */
    @Test
    public void testIlbc() throws Exception {
        for (int size : new int[] { 38, 50 }) {
            // Packets of 20 or 30 ms
            ByteBuffer audio = ByteBuffer.allocate(9 + 60 * size);
            audio.put((size == 38 ? "#!iLBC20\n" : "#!iLBC30\n").getBytes(StandardCharsets.US_ASCII));
            while (audio.hasRemaining()) {
                for (int i = 0; i < size - 1; i++) {
                    audio.put((byte) (i * 73 + 41));
                }
                audio.put((byte) 0);
            }
            short[] samples = convert(write(size + ".lbc", audio.array()));
            assertEquals(60 * (size == 38 ? 0.02 : 0.03) * RATE, samples.length, RATE / 50);
            int start = peak(samples, 0, RATE / 10);
            int rest = peak(samples, RATE / 10, samples.length);
            assertTrue(start + " " + rest, rest > 100 && start <= 1.5 * rest);
        }
    }

    private static int peak(short[] samples, int from, int to) {
        return IntStream.range(from, to).map(i -> Math.abs(samples[i])).max().getAsInt();
    }

    @Test
    public void testAudioOfVideo() throws Exception {
        assertTrue(convert(getResource("/video/short_video_long_audio.mp4")).length > RATE);
    }

    @Test
    public void testNoAudio() throws Exception {
        long crashed = FFmpegHelper.getCrashedCount();
        assertFalse(converter.toWav(getResource("/video/colors.mp4"), newOutput(), TIMEOUT));
        assertFalse(converter.toWav(write("text.mp3", "no audio".getBytes(StandardCharsets.US_ASCII)), newOutput(),
                TIMEOUT));
        assertFalse(converter.toWav(write("empty.amr", new byte[0]), newOutput(), TIMEOUT));
        assertEquals(crashed, FFmpegHelper.getCrashedCount());
    }

    /**
     * Without its end, what there is of it is converted.
     */
    @Test
    public void testOtherDataBeforeWavHeader() throws Exception {
        byte[] wav = wav(RATE, tone(500, RATE, LEVEL));
        byte[] bytes = new byte[5000 + wav.length];
        new Random(1).nextBytes(bytes);
        System.arraycopy(wav, 0, bytes, 5000, wav.length);
        short[] samples = convert(write("later.wav", bytes));
        assertEquals(RATE, samples.length);
        assertLevel(LEVEL, samples, 500);

        // Just the names of the format
        Arrays.fill(bytes, 5012, bytes.length, (byte) 'x');
        assertFalse(converter.toWav(write("other.wav", bytes), newOutput(), TIMEOUT));
    }

    @Test
    public void testTruncated() throws Exception {
        byte[] wav = wav(16000, tone(300, 16000, LEVEL));
        short[] samples = convert(write("truncated.wav", Arrays.copyOf(wav, 44 + RATE * 2 * 3 / 4 + 1)));
        assertEquals(RATE * 3 / 4, samples.length);
        assertLevel(LEVEL, samples, 300);
    }

    @Test
    public void testStream() throws Exception {
        File audio = getResource("/audio/format_change.aac");
        File wav = newOutput();
        try (SeekableInputStream in = new SeekableFileInputStream(audio)) {
            assertTrue(converter.toWav(in, "item.aac", wav, TIMEOUT));
        }
        assertArrayEquals(convert(audio), read(wav));
    }

    /**
     * @param failures
     *            how many times reading the second half of the audio fails.
     */
    private static SeekableInputStream failing(File audio, int failures) throws IOException {
        int[] left = { failures };
        return new SeekableFileInputStream(audio) {
            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                if (position() + len > size() / 2 && left[0] > 0) {
                    left[0]--;
                    throw new IOException("Not read");
                }
                return super.read(b, off, len);
            }
        };
    }

    /**
     * What is converted of audio that can't be read to its end is not taken as all of
     * it. If the error does not last, all is converted.
     */
    @Test
    public void testReadErrors() throws Exception {
        File audio = write("long.wav", wav(16000, new IntToDoubleFunction[] { tone(300, 16000, LEVEL) }, 10));
        short[] all = convert(audio);
        assertEquals(10 * RATE, all.length);
        long started = FFmpegHelper.getStartedCount();
        File wav = newOutput();
        try (SeekableInputStream in = failing(audio, 1)) {
            assertTrue(converter.toWav(in, "item.wav", wav, TIMEOUT));
        }
        assertArrayEquals(all, read(wav));

        try (SeekableInputStream in = failing(audio, Integer.MAX_VALUE)) {
            IOException e = assertThrows(IOException.class, () -> converter.toWav(in, "item.wav", wav, TIMEOUT));
            assertTrue(e.toString(), e.getMessage().contains("Not read"));
        }
        // The helper is not ended because of it, and the next audio is not affected
        try (SeekableInputStream in = failing(audio, 0)) {
            assertTrue(converter.toWav(in, "item.wav", wav, TIMEOUT));
        }
        assertArrayEquals(all, read(wav));
        assertEquals(started, FFmpegHelper.getStartedCount());
    }

    /**
     * As {@link #testReadErrors}, of files, which the helper reads by itself.
     */
    @Test
    public void testReadErrorOfFile() throws Exception {
        byte[] audio = wav(16000, new IntToDoubleFunction[] { tone(300, 16000, LEVEL) }, 10);
        FFmpegLibs.Reader reader = new FFmpegLibs.Reader() {
            @Override
            public long size() {
                return audio.length;
            }

            @Override
            public int read(long position, byte[] buffer, int length) throws IOException {
                int n = (int) Math.min(length, audio.length / 2 - position);
                if (n <= 0) {
                    throw new IOException("Not read");
                }
                System.arraycopy(audio, (int) position, buffer, 0, n);
                return n;
            }
        };
        FFmpegAudio.Result result = FFmpegAudio.convert(reader, "long.wav", newOutput(), RATE, TIMEOUT);
        assertTrue(result.toString(), result.length > 0 && result.length < 10 * RATE * 2);
        assertTrue(result.toString(), result.error != null && result.error.contains("Not read"));
    }

    /**
     * What could not be read of a video or audio is not told of the next one, which
     * is a file.
     */
    @Test
    public void testReadErrorOfLastOne() throws Exception {
        byte[] audio = wav(16000, new IntToDoubleFunction[] { tone(300, 16000, LEVEL) }, 1);
        FFmpegHelper helper = FFmpegHelper.acquire();
        boolean ok = false;
        try {
            assertNull(helper.open(new FFmpegLibs.Reader() {
                @Override
                public long size() {
                    return audio.length;
                }

                @Override
                public int read(long position, byte[] buffer, int length) throws IOException {
                    throw new IOException("Not read");
                }
            }, "a.wav", TIMEOUT));
            assertNotNull(helper.getReadError());
            assertNotNull(helper.open(write("a.wav", audio), TIMEOUT));
            assertNull(helper.getReadError());
            helper.close();
            ok = true;
        } finally {
            FFmpegHelper.release(helper, ok);
        }
    }

    @Test
    public void testTimeout() throws Exception {
        File audio = write("mono.wav", wav(8000, tone(300, 8000, LEVEL)));
        try (FFmpegLibs.FileReader reader = new FFmpegLibs.FileReader(audio)) {
            assertTrue(FFmpegAudio.convert(reader, "mono.wav", newOutput(), RATE, 0).timeout);
        }
        try {
            converter.toWav(audio, newOutput(), 0);
            fail("No timeout");
        } catch (TimeoutException e) {
            // expected
        }
        // The helper can be used again
        assertLevel(LEVEL, convert(audio), 300);
    }

    /**
     * An audio that aborts its own conversion when it is read.
     */
    private SeekableInputStream aborting(byte[] content, int[] reads) {
        return new SeekableInputStream() {

            private final ByteArrayInputStream in = new ByteArrayInputStream(content);
            private long position;

            @Override
            public void seek(long pos) {
                in.reset();
                in.skip(position = pos);
            }

            @Override
            public long position() {
                return position;
            }

            @Override
            public long size() {
                return content.length;
            }

            @Override
            public int read() {
                position++;
                return in.read();
            }

            @Override
            public int read(byte[] b, int off, int len) {
                if (reads[0]++ == 0) {
                    AudioConverter.shutdown();
                }
                int n = in.read(b, off, len);
                position += Math.max(0, n);
                return n;
            }
        };
    }

    /**
     * As when a file crashes the libraries, or the processing is interrupted: just
     * that conversion fails.
     */
    @Test
    public void testAborted() throws Exception {
        byte[] audio = wav(16000, tone(300, 16000, LEVEL));
        long crashed = FFmpegHelper.getCrashedCount();
        int[] reads = { 0 };
        assertFalse(converter.toWav(aborting(audio, reads), "audio.wav", newOutput(), TIMEOUT));
        assertTrue(reads[0] > 0);
        assertEquals(crashed + 1, FFmpegHelper.getCrashedCount());
        assertLevel(LEVEL, convert(write("audio.wav", audio)), 300);
    }

    /**
     * When the processing is aborted the helpers end, and no other one is started by
     * the threads that were interrupted.
     */
    @Test
    public void testNoHelperIfInterrupted() throws Exception {
        FFmpegHelper.release(FFmpegHelper.acquire(), true);
        Thread.currentThread().interrupt();
        try {
            assertThrows(IOException.class, FFmpegHelper::acquire);
        } finally {
            assertTrue(Thread.interrupted());
        }
        FFmpegHelper.release(FFmpegHelper.acquire(), true);
    }

    /**
     * A conversion that takes too long is killed: when it is told, its file can be
     * deleted.
     */
    @Test
    public void testFileOfKilledHelper() throws Exception {
        byte[] audio = wav(RATE, new IntToDoubleFunction[] { tone(300, RATE, LEVEL) }, 200);
        for (int i = 0; i < 3; i++) {
            FFmpegHelper helper = FFmpegHelper.acquire();
            File wav = newOutput();
            FFmpegLibs.Reader reader = new FFmpegLibs.Reader() {
                @Override
                public long size() {
                    return audio.length;
                }

                @Override
                public int read(long position, byte[] buffer, int length) {
                    if (position > audio.length / 2) {
                        // In the middle of it, as the watchdog does
                        helper.killIfRunning(helper.currentExchange());
                    }
                    int n = (int) Math.min(length, audio.length - position);
                    System.arraycopy(audio, (int) position, buffer, 0, n);
                    return n;
                }
            };
            try {
                assertThrows(FFmpegHelper.HelperTimeoutException.class,
                        () -> helper.convertAudio(null, reader, "long.wav", wav, RATE, TIMEOUT));
                assertTrue("not deleted", wav.delete());
            } finally {
                FFmpegHelper.release(helper, false);
            }
        }
    }

    /**
     * A helper in use is waited for, but not for long.
     */
    @Test
    public void testHelperInUse() throws Exception {
        AudioConverter.shutdown();
        FFmpegHelper helper = FFmpegHelper.acquire();
        Thread release = new Thread(() -> {
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                // releases it
            }
            FFmpegHelper.release(helper, true);
        });
        release.start();
        FFmpegHelper same = FFmpegHelper.acquire(60000);
        release.join();
        try {
            assertSame(helper, same);
            FFmpegHelper other = FFmpegHelper.acquire(100);
            FFmpegHelper.release(other, true);
            assertNotSame(helper, other);
        } finally {
            FFmpegHelper.release(same, true);
        }
    }

    /**
     * Makes the helpers started from now on fail, or not anymore.
     *
     * @return the folder of the libraries that was set.
     */
    private static String setLibraries(String path) {
        return path == null ? System.clearProperty(FFmpegLibs.PATH_PROPERTY)
                : System.setProperty(FFmpegLibs.PATH_PROPERTY, path);
    }

    /**
     * The libraries can't be loaded for some time when the processing starts, e.g.
     * because an antivirus has them.
     */
    @Test
    public void testLibrariesBlockedAtFirst() throws Exception {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        AudioConverter.shutdown();
        File folder = temporary.newFolder("blocked");
        // As if they were there
        assertTrue(new File(folder, "windows-x86_64").mkdir());
        assertTrue(new File(folder, "windows-arm64").mkdir());
        String path = setLibraries(folder.getPath());
        try {
            assertThrows(IOException.class, FFmpegHelper::acquire);
            FutureTask<String> version = new FutureTask<>(AudioConverter::checkAvailable);
            new Thread(version).start();
            Thread.sleep(1500);
            assertFalse("not waiting", version.isDone());
            setLibraries(path);
            assertNotNull(version.get(20, TimeUnit.SECONDS));
        } finally {
            setLibraries(path);
        }
    }

    /**
     * Another helper can't be started, e.g. the computer is short of memory: the one
     * in use is waited for, and used again.
     */
    @Test
    public void testStartFailureWithOtherHelper() throws Exception {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        AudioConverter.shutdown();
        FFmpegHelper helper = FFmpegHelper.acquire();
        String path = setLibraries(temporary.newFolder("none").getPath());
        try {
            FutureTask<FFmpegHelper> second = new FutureTask<>(FFmpegHelper::acquire);
            new Thread(second).start();
            Thread.sleep(2500);
            assertFalse("not waiting", second.isDone());
            FFmpegHelper.release(helper, true);
            FFmpegHelper same = second.get(5, TimeUnit.SECONDS);
            FFmpegHelper.release(same, true);
            assertSame(helper, same);
        } finally {
            setLibraries(path);
        }
    }

    /**
     * No helper can be started for some time: then it is not tried with each file, but
     * it is again later.
     */
    @Test
    public void testStartAgainAfterFailures() throws Exception {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        AudioConverter.shutdown();
        long failures = FFmpegHelper.maxStartFailuresNanos;
        long disabled = FFmpegHelper.disabledNanos;
        String path = setLibraries(temporary.newFolder("missing").getPath());
        try {
            FFmpegHelper.maxStartFailuresNanos = 0;
            FFmpegHelper.disabledNanos = 1000000000L;
            for (int i = 0; i < 3; i++) {
                assertThrows(IOException.class, AudioConverter::checkAvailable);
            }
            setLibraries(path);
            IOException e = assertThrows(IOException.class, AudioConverter::checkAvailable);
            assertTrue(e.getMessage(), e.getMessage().contains("see the errors above"));
            Thread.sleep(1100);
            assertNotNull(AudioConverter.checkAvailable());
            assertNotNull(AudioConverter.checkAvailable());
        } finally {
            setLibraries(path);
            FFmpegHelper.maxStartFailuresNanos = failures;
            FFmpegHelper.disabledNanos = disabled;
        }
    }

    /**
     * The libraries can't be used anymore while several workers ask for helpers: one
     * of them is being started almost always, but they do not try for ever.
     */
    @Test
    public void testNoneStartsForSeveralWorkers() throws Exception {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        AudioConverter.shutdown();
        long failures = FFmpegHelper.maxStartFailuresNanos;
        long disabled = FFmpegHelper.disabledNanos;
        String path = setLibraries(temporary.newFolder("gone").getPath());
        ExecutorService workers = Executors.newFixedThreadPool(6);
        try {
            FFmpegHelper.maxStartFailuresNanos = 1000000000L;
            FFmpegHelper.disabledNanos = 3000000000L;
            long end = System.nanoTime() + 20000000000L;
            List<Future<Boolean>> results = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                results.add(workers.submit(() -> {
                    while (System.nanoTime() < end) {
                        IOException e = assertThrows(IOException.class, FFmpegHelper::acquire);
                        if (e.getMessage().contains("see the errors above")) {
                            return true;
                        }
                    }
                    return false;
                }));
            }
            for (Future<Boolean> result : results) {
                assertTrue("still trying", result.get());
            }
        } finally {
            workers.shutdown();
            setLibraries(path);
            FFmpegHelper.maxStartFailuresNanos = failures;
            FFmpegHelper.disabledNanos = disabled;
        }
        // Until it is tried again
        Thread.sleep(3100);
        assertNotNull(AudioConverter.checkAvailable());
    }

    /**
     * A case may not have the libraries: those of the installation are used to make
     * a report from it.
     */
    @Test
    public void testLibrariesOfInstallation() throws IOException {
        File caseFolder = temporary.newFolder("case");
        File installation = temporary.newFolder("installation");
        File libraries = new File(installation, "tools/ffmpeg");
        assertTrue(libraries.mkdirs());
        String[] keys = { FFmpegLibs.PATH_PROPERTY, IConfigurationDirectory.IPED_APP_ROOT,
                IConfigurationDirectory.IPED_ROOT };
        String[] values = new String[keys.length];
        for (int i = 0; i < keys.length; i++) {
            values[i] = System.clearProperty(keys[i]);
        }
        try {
            System.setProperty(IConfigurationDirectory.IPED_APP_ROOT, caseFolder.getPath());
            System.setProperty(IConfigurationDirectory.IPED_ROOT, installation.getPath());
            assertEquals(libraries, FFmpegProcess.getLibraries());
            // The player of the case does not use them
            assertEquals(new File(caseFolder, "tools/ffmpeg"), FFmpegLibs.getFolder());
            File own = new File(caseFolder, "tools/ffmpeg");
            assertTrue(own.mkdirs());
            assertEquals(own, FFmpegProcess.getLibraries());
        } finally {
            for (int i = 0; i < keys.length; i++) {
                if (values[i] == null) {
                    System.clearProperty(keys[i]);
                } else {
                    System.setProperty(keys[i], values[i]);
                }
            }
        }
        assertNotNull(FFmpegProcess.getBuilder(FFmpegServer.class));
    }

    /**
     * It is told why they can't be used. Those of the system are used just on Linux.
     */
    @Test
    public void testLibrariesMissing() throws IOException {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        AudioConverter.shutdown();
        File empty = temporary.newFolder("empty");
        String path = System.setProperty(FFmpegLibs.PATH_PROPERTY, empty.getPath());
        try {
            AudioConverter.checkAvailable();
            fail("Libraries found");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("Not found in " + empty));
        } finally {
            if (path == null) {
                System.clearProperty(FFmpegLibs.PATH_PROPERTY);
            } else {
                System.setProperty(FFmpegLibs.PATH_PROPERTY, path);
            }
        }
        assertNotNull(AudioConverter.checkAvailable());
    }
}
