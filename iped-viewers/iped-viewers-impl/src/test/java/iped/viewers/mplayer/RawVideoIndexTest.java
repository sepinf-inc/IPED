package iped.viewers.mplayer;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.channels.SeekableByteChannel;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

import iped.io.IStreamSource;
import iped.io.SeekableInputStream;

public class RawVideoIndexTest {

    private static final double FRAME = 2002 / 60000.0;

    /**
     * A stream that is read as slowly as the test wants, and has parts that can't be
     * read.
     */
    static final class SlowSource implements IStreamSource {
        final byte[] bytes;
        // What can be read
        private long limit = Long.MAX_VALUE;
        volatile long badFrom = Long.MAX_VALUE;
        volatile long badTo = Long.MAX_VALUE;
        // Streams that were not closed yet, and reads that failed
        final AtomicInteger open = new AtomicInteger();
        final AtomicInteger failed = new AtomicInteger();
        // If all that comes before a position must be read
        volatile boolean compressed;
        volatile long read;
        // If a read does not return, up to the limit
        volatile boolean waiting;

        SlowSource(byte[] bytes) {
            this.bytes = bytes;
        }

        synchronized void setLimit(long limit) {
            this.limit = limit;
            notifyAll();
        }

        private synchronized void waitFor(long position) throws IOException {
            try {
                while (position >= limit) {
                    waiting = true;
                    wait();
                }
            } catch (InterruptedException e) {
                throw new IOException(e);
            }
        }

        @Override
        public SeekableInputStream getDirectInputStream() throws IOException {
            BytesStream in = new BytesStream(bytes, Integer.MAX_VALUE);
            open.incrementAndGet();
            return new SeekableInputStream() {
                @Override
                public int read() throws IOException {
                    byte[] one = new byte[1];
                    return read(one, 0, 1) < 0 ? -1 : one[0] & 0xFF;
                }

                @Override
                public int read(byte[] b, int offset, int length) throws IOException {
                    long at = in.position();
                    waitFor(at);
                    if (at + length > badFrom && at < badTo) {
                        failed.incrementAndGet();
                        throw new IOException("Can't be read");
                    }
                    long most;
                    synchronized (SlowSource.this) {
                        most = limit - at;
                    }
                    int n = in.read(b, offset, (int) Math.min(length, most));
                    read = Math.max(read, in.position());
                    return n;
                }

                @Override
                public long approach(long position) {
                    return compressed ? position : 0;
                }

                @Override
                public void seek(long position) throws IOException {
                    in.seek(position);
                }

                @Override
                public long position() throws IOException {
                    return in.position();
                }

                @Override
                public long size() throws IOException {
                    return in.size();
                }

                @Override
                public void close() throws IOException {
                    open.decrementAndGet();
                    in.close();
                }
            };
        }

        @Override
        public SeekableInputStream getSeekableInputStream() throws IOException {
            throw new AssertionError("Must be read directly");
        }

        @Override
        public SeekableByteChannel getSeekableByteChannel() throws IOException {
            throw new IOException("Not read in these tests");
        }

        @Override
        public File getTempFile() throws IOException {
            throw new IOException("No temporary files");
        }
    }

    private static RawVideoIndex open(SlowSource source) throws IOException {
        try (SeekableInputStream in = source.getDirectInputStream()) {
            return RawVideoIndex.open(source, "test", in);
        }
    }

    private static byte[] readAll(IStreamSource source) throws IOException {
        try (SeekableInputStream in = source.getDirectInputStream()) {
            return in.readAllBytes();
        }
    }

    private static void waitFor(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long end = System.currentTimeMillis() + 5000;
        while (!condition.getAsBoolean()) {
            assertTrue("Timeout", System.currentTimeMillis() < end);
            Thread.sleep(2);
        }
    }

    @Test
    public void testWhole() throws Exception {
        byte[] stream = RawVideoWriter.h264(3, 9);
        SlowSource source = new SlowSource(stream);
        RawVideoIndex index = open(source);
        index.await(5000, () -> false);
        assertTrue(index.isComplete());
        assertEquals(30 * FRAME, index.getDuration(), 1e-9);
        assertEquals(30 * FRAME, index.getTimeRead(), 1e-9);
        RawVideoIndex.Part part = index.getPart();
        assertTrue(part.complete());
        assertEquals(30 * FRAME, part.duration(), 1e-9);
        // The header, and then the stream as it is
        byte[] file = readAll(part.source());
        int header = file.length - stream.length;
        assertArrayEquals(stream, Arrays.copyOfRange(file, header, file.length));
        Mp4IndexTest.Mp4 mp4 = new Mp4IndexTest.Mp4(Arrays.copyOf(file, header));
        assertEquals(30, mp4.count);
        assertEquals(header + 1, mp4.offsets[0]);
        waitFor(() -> source.open.get() == 0);
    }

    @Test
    public void testIndexedStream() throws Exception {
        byte[] stream = RawVideoWriter.h264(1, 3);
        SlowSource item = new SlowSource(stream);
        RawVideoIndex index = open(item);
        index.await(5000, () -> false);
        IStreamSource source = index.getPart().source();
        byte[] file = readAll(source);
        int header = file.length - stream.length;
        try (SeekableInputStream in = source.getDirectInputStream()) {
            assertEquals(file.length, in.size());
            assertEquals(0, in.approach(header + 7));
            item.compressed = true;
            assertEquals(7, in.approach(header + 7));
            assertEquals(0, in.approach(header - 1));
            byte[] buffer = new byte[100];
            for (int at : new int[] { header - 1, 0, header, header + 7, file.length - 1, 5, header - 50 }) {
                in.seek(at);
                assertEquals(at, in.position());
                assertEquals(file[at] & 0xFF, in.read());
                assertEquals(at + 1, in.position());
                in.seek(at);
                int length = Math.min(buffer.length, file.length - at);
                assertEquals(length, in.readNBytes(buffer, 0, length));
                assertArrayEquals(Arrays.copyOfRange(file, at, at + length), Arrays.copyOf(buffer, length));
                assertEquals(at + length, in.position());
            }
            in.seek(3);
            assertEquals(header, in.skip(header));
            assertEquals(file[header + 3] & 0xFF, in.read());
            assertEquals(file.length - header - 4, in.skip(1 << 30));
            assertEquals(-1, in.read());
            assertEquals(-1, in.read(buffer, 0, 10));
        }
    }

    /**
     * What was read until a moment can be played: up to its last key frame, as the
     * order of the frames after it is not known yet.
     */
    @Test
    public void testParts() throws Exception {
        // 3 MB
        byte[] stream = RawVideoWriter.h264(100, 300);
        SlowSource source = new SlowSource(stream);
        source.setLimit(1 << 20);
        RawVideoIndex index = open(source);
        assertTrue(await(index, 100, false) >= 90);
        assertTrue(await(index, 10000, true) < 5000);
        assertFalse(index.isComplete());
        source.setLimit(2 << 20);
        RawVideoParser parser = new H264Parser();
        parser.read(stream, 2 << 20, 0, false);
        double read = parser.countToKey * FRAME;
        assertEquals(0, parser.countToKey % 301);
        waitFor(() -> Math.abs(index.getTimeRead() - read) < 1e-9);
        RawVideoIndex.Part part = index.getPart();
        assertFalse(part.complete());
        assertEquals(read, part.duration(), 1e-9);
        // As if the rest was like it
        double all = 30100 * FRAME;
        assertEquals(all, index.getDuration(), all / 100);
        byte[] file = readAllNow(part.source(), source);
        Mp4IndexTest.Mp4 mp4 = new Mp4IndexTest.Mp4(Arrays.copyOf(file, file.length - stream.length));
        assertEquals(Math.round(read / FRAME), mp4.count);
        index.await(5000, () -> false);
        assertTrue(index.isComplete());
        assertEquals(all, index.getDuration(), 1e-9);
        assertEquals(all, index.getPart().duration(), 1e-9);
        // Each frame begins with a start code
        file = readAll(index.getPart().source());
        mp4 = new Mp4IndexTest.Mp4(Arrays.copyOf(file, file.length - stream.length));
        assertEquals(30100, mp4.count);
        for (int i = 0; i < mp4.count; i++) {
            int at = (int) mp4.offsets[i];
            assertTrue(String.valueOf(i), file[at] == 0 && file[at + 1] == 0 && file[at + 2] == 1);
        }
    }

    /**
     * @return for how long it waited, in milliseconds.
     */
    private static long await(RawVideoIndex index, long millis, boolean mustStop) {
        long begin = System.nanoTime();
        index.await(millis, () -> mustStop);
        return (System.nanoTime() - begin) / 1000000;
    }

    private static byte[] readAllNow(IStreamSource part, SlowSource source) throws IOException {
        source.setLimit(Long.MAX_VALUE);
        return readAll(part);
    }

    /**
     * Another file is opened: it must not go on reading this one.
     */
    @Test
    public void testClose() throws Exception {
        SlowSource source = new SlowSource(RawVideoWriter.h264(200, 300));
        source.setLimit(2 << 20);
        RawVideoIndex index = open(source);
        waitFor(() -> index.getTimeRead() > 0 && source.waiting);
        index.close();
        assertTrue(await(index, 10000, false) < 5000);
        // It does not wait for the read that does not return
        waitFor(() -> Thread.getAllStackTraces().keySet().stream().noneMatch(t -> t.getName().equals("RawVideoIndex")));
        assertEquals(1, source.open.get());
        source.setLimit(Long.MAX_VALUE);
        waitFor(() -> source.open.get() == 0);
        assertFalse(index.isComplete());
        assertTrue(source.read < source.bytes.length);
    }

    @Test
    public void testUnreadableParts() throws Exception {
        byte[] stream = RawVideoWriter.h264(100, 300);
        SlowSource source = new SlowSource(stream);
        // A part of the second MB, where some frames are
        source.badFrom = 1500000;
        source.badTo = 1510000;
        RawVideoIndex index = open(source);
        index.await(5000, () -> false);
        assertTrue(index.isComplete());
        double lost = 30100 - index.getDuration() / FRAME;
        assertTrue(String.valueOf(lost), lost > 50 && lost < 200);
        // Each part is tried just a few times: a disk takes seconds for it
        assertTrue(String.valueOf(source.failed), source.failed.get() < 10);

        // It can't be read after the first MB: what was read is played
        SlowSource cut = new SlowSource(Arrays.copyOf(stream, 8 << 20));
        cut.badFrom = (1 << 20) + 100000;
        RawVideoIndex other = open(cut);
        other.await(5000, () -> false);
        assertTrue(other.isComplete());
        assertTrue(other.getDuration() > 9000 * FRAME);
        assertTrue(other.getDuration() < 13000 * FRAME);
        waitFor(() -> cut.open.get() == 0);
    }

    @Test
    public void testOthers() throws Exception {
        byte[] mp4 = new byte[2000];
        System.arraycopy(new byte[] { 0, 0, 0, 0x18, 'f', 't', 'y', 'p' }, 0, mp4, 0, 8);
        for (byte[] bytes : new byte[][] { mp4, new byte[0], { 0, 0, 1 }, new byte[3000], "text".getBytes() }) {
            SlowSource source = new SlowSource(bytes);
            assertNull(open(source));
            // Just its first bytes
            assertTrue(source.read <= 16);
        }
        // After more zeros
        byte[] stream = RawVideoWriter.h264(1, 3);
        byte[] later = new byte[stream.length + 5];
        System.arraycopy(stream, 0, later, 5, stream.length);
        RawVideoIndex index = open(new SlowSource(later));
        assertNotNull(index);
        index.await(5000, () -> false);
        assertEquals(4 * FRAME, index.getDuration(), 1e-9);
    }
}
