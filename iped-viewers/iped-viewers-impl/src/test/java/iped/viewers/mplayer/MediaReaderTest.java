package iped.viewers.mplayer;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.stream.LongStream;

import org.junit.After;
import org.junit.Test;

import iped.io.SeekableInputStream;
import iped.utils.ReopenedSeekableInputStream;
import iped.viewers.localization.Messages;

/**
 * Tests how an item is read for the player.
 */
public class MediaReaderTest {

    private static final int BLOCK = MediaReader.BLOCK;
    private static final int UNIT = UnreadableParts.UNIT;
    private static final long KEPT = 4 << 20;

    private MediaReader reader;
    private TestSource source;

    private MediaReader read(TestSource testSource) {
        return read(testSource, KEPT);
    }

    private MediaReader read(TestSource testSource, long kept) {
        source = testSource;
        reader = new MediaReader(testSource, "a.mp4", kept);
        return reader;
    }

    @After
    public void close() throws InterruptedException {
        if (reader != null) {
            reader.close();
            // The stream is closed by the thread that reads
            waitFor(() -> source.getOpen() == 0);
            assertEquals("Used by two threads, or after it was closed", 0, source.misused.get());
        }
    }

    private static void waitFor(BooleanSupplier condition) throws InterruptedException {
        long end = System.currentTimeMillis() + 30000;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > end) {
                throw new AssertionError("Timeout");
            }
            Thread.sleep(2);
        }
    }

    private byte[] get(long position) throws IOException {
        byte[] block = reader.get(position, 20000);
        assertNotNull("Not read in time", block);
        return block;
    }

    /**
     * Checks the bytes given, which are zeros from a position to another.
     */
    private void check(long position, int length, long zerosFrom, long zerosTo) throws IOException {
        long at = position;
        while (at < position + length) {
            byte[] block = get(at);
            int offset = (int) (at % BLOCK);
            assertTrue("Ended at " + at, offset < block.length);
            for (int i = offset; i < block.length && at < position + length; i++, at++) {
                byte expected = at >= zerosFrom && at < zerosTo ? 0 : source.data[(int) at];
                if (block[i] != expected) {
                    assertEquals("At " + at, expected, block[i]);
                }
            }
        }
    }

    private void check(long position, int length) throws IOException {
        check(position, length, 0, 0);
    }

    @Test
    public void testOneStreamForAll() throws IOException {
        read(new TestSource(3 * (int) KEPT + 1000));
        assertEquals(source.data.length, reader.getSize());
        Random random = new Random(1);
        for (int i = 0; i < 300; i++) {
            check(random.nextInt(source.data.length - 100), 100);
            assertTrue(reader.getKept() + " bytes kept", reader.getKept() <= KEPT);
        }
        // The last block is shorter, and there is nothing after it
        long last = source.data.length / BLOCK * BLOCK;
        assertEquals(source.data.length - last, get(last).length);
        assertEquals(0, get(source.data.length).length);
        assertEquals(1, source.opened.get());
        assertNull(reader.getError());
        assertNull(reader.getUnreadable());
    }

    /**
     * What was read last is not read again.
     */
    @Test
    public void testKept() throws Exception {
        read(new TestSource(40 * BLOCK));
        check(0, 20 * BLOCK);
        waitForRest();
        long bytes = source.getBytesRead();
        for (int i = 19; i >= 0; i--) {
            check(i * BLOCK, 1000);
        }
        waitForRest();
        assertEquals(bytes, source.getBytesRead());
    }

    /**
     * Only the sectors that can't be read are zeros, wherever the reads that fail
     * start, and they are not tried again.
     */
    @Test
    public void testUnreadablePart() throws IOException {
        long from = 5 * BLOCK + 3 * UNIT;
        read(new TestSource(40 * BLOCK).unreadable(from + 10, from + 2 * UNIT - 10));
        check(0, 40 * BLOCK, from, from + 2 * UNIT);
        assertNull(reader.getError());
        // In KB
        assertTrue(reader.getUnreadable(), reader.getUnreadable().contains("8"));
        assertTrue(reader.getUnreadable(), reader.getUnreadable().contains("Bad sector"));
        // Read again, as it is not kept anymore: not from the damaged part
        reader.close();
        read(new TestSource(40 * BLOCK).unreadable(from, from + UNIT), 8 * BLOCK);
        check(0, 40 * BLOCK, from, from + UNIT);
        int failed = source.failed.get();
        check(0, 40 * BLOCK, from, from + UNIT);
        assertEquals(failed, source.failed.get());
        // The stream was opened again after the errors, not after each read
        assertTrue(source.opened + " streams", source.opened.get() > 1 && source.opened.get() <= 5);
    }

    /**
     * A stream that gives the bytes before the damage loses none of them.
     */
    @Test
    public void testReadUpToTheDamage() throws IOException {
        long from = 2 * BLOCK + 1000;
        TestSource partial = new TestSource(10 * BLOCK);
        partial.before = (position, length) -> {
            if (position >= from && position < from + 5000) {
                throw new IOException("Bad sector");
            }
            if (position < from && position + length > from) {
                throw new PartialRead((int) (from - position));
            }
        };
        read(partial.withPartialReads());
        check(0, (int) from);
        check(from + 5000 + UNIT, 5 * BLOCK);
        assertNull(reader.getError());
    }

    @Test
    public void testStartUnreadable() throws IOException {
        read(new TestSource(10 * BLOCK).unreadable(0, 512));
        check(0, 10 * BLOCK, 0, UNIT);
        assertNull(reader.getError());
        try (InputStream in = reader.newInputStream()) {
            assertEquals(0, in.read());
            assertArrayEquals(new byte[100], in.readNBytes(100));
        }
    }

    /**
     * Something that fails once is read again.
     */
    @Test
    public void testErrorOnce() throws IOException {
        TestSource once = new TestSource(10 * BLOCK);
        AtomicInteger reads = new AtomicInteger();
        once.before = (position, length) -> {
            if (reads.incrementAndGet() == 3) {
                throw new IOException("The server ended");
            }
        };
        read(once);
        check(0, 10 * BLOCK);
        assertNull(reader.getError());
        assertNull(reader.getUnreadable());
        assertEquals(2, source.opened.get());
    }

    /**
     * Each failure takes long: a large part is given up after a few of them.
     */
    @Test
    public void testSlowFailures() throws IOException {
        long from = 10 * BLOCK;
        long to = from + (24 << 20);
        AtomicLong time = new AtomicLong(1);
        TestSource slow = new TestSource(40 << 20);
        slow.before = (position, length) -> {
            if (position < to && position + length > from) {
                time.addAndGet(300_000_000);
                throw new IOException("Bad sector");
            }
        };
        read(slow);
        reader.clock = time::get;
        check(0, (int) (from + (1 << 20)), from, from + (1 << 20));
        // There is something to play after it
        check(40 * (1 << 20) - 1000, 1000);
        assertTrue(source.failed + " failures", source.failed.get() <= 18);
        // Not opened again after each one: a compressed file would be read from its
        // start
        assertTrue(source.opened + " streams", source.opened.get() <= 4);
        assertNull(reader.getError());
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            throw new AssertionError("Interrupted: it could close a channel used by others", e);
        }
    }

    /**
     * Nothing can be read from a position on: it is told, and not given as zeros up
     * to the end.
     */
    @Test
    public void testRestUnreadable() throws Exception {
        long from = 3 * BLOCK + 2 * UNIT;
        read(new TestSource(80 * BLOCK).unreadable(from, Long.MAX_VALUE));
        check(0, (int) from);
        long position = from;
        int zeros = 0;
        while (true) {
            byte[] block = get(position);
            int offset = (int) (position % BLOCK);
            if (offset >= block.length) {
                break;
            }
            zeros += block.length - offset;
            position += block.length - offset;
        }
        assertTrue(zeros + " zeros", zeros <= 2 << 20);
        assertTrue(reader.getError(), reader.getError().contains(String.valueOf(from / 1024)));
        assertTrue(reader.getError(), reader.getError().contains("Bad sector"));
        // What comes before still can
        check(0, (int) from);
        assertEquals(0, get(70 * BLOCK).length);
        assertTrue(source.failed + " failures", source.failed.get() < 300);
        try (InputStream in = reader.newInputStream()) {
            assertThrows(IOException.class, () -> in.readAllBytes());
        }
    }

    /**
     * A bad sector is met first, as when the index of a video is at its end: what
     * comes before is still read in large pieces, up to its block.
     */
    @Test
    public void testLargeReadsBeforeDamage() throws Exception {
        long bad = 900 * BLOCK + 5000;
        read(new TestSource(1000 * BLOCK).unreadable(bad, bad + 512).unreadable(500 * BLOCK, 500 * BLOCK + 1));
        // All is fast
        reader.clock = () -> 1;
        readAhead(890);
        assertNotNull(reader.getUnreadable());
        readAhead(490);
        List<long[]> reads = readOn(0, 100);
        long most = reads.stream().mapToLong(r -> r[1]).max().getAsLong();
        assertTrue(most + " bytes at once", most >= 4 * BLOCK);
        // Not kept anymore: read in one piece up to the block known as damaged
        int failed = source.failed.get();
        reads = read(886, 889, 893);
        assertTrue(reads.stream().anyMatch(r -> r[1] > BLOCK && r[0] + r[1] == 900 * BLOCK));
        assertEquals(failed, source.failed.get());
    }

    /**
     * A large read failed, and the player went elsewhere: when it comes back, what
     * failed is read block by block, as it would fail again.
     */
    @Test
    public void testLargeReadFailsOnce() throws Exception {
        long bad = 900 * BLOCK + 5000;
        CountDownLatch reached = new CountDownLatch(1);
        CountDownLatch goOn = new CountDownLatch(1);
        TestSource item = new TestSource(1000 * BLOCK);
        item.before = (position, length) -> {
            if (position <= bad && position + length > bad) {
                reached.countDown();
                TestSource.await(goOn);
                throw new IOException("Bad sector");
            }
        };
        read(item);
        reader.clock = () -> 1;
        MediaReader.Place place = reader.goTo(880 * BLOCK);
        // Until it is read ahead there
        for (long number = 880; number < 890; number++) {
            assertNotNull(reader.get(place, number * BLOCK, 20000));
        }
        TestSource.await(reached);
        for (int i = 0; i < 20; i++) {
            reader.goTo(0);
        }
        goOn.countDown();
        assertNotNull(reader.get(0, 20000));
        waitFor(reader::isIdle);
        assertEquals(1, source.failed.get());
        // What was read before it is not kept anymore
        readOn(0, 100);
        readOn(890, 910);
        // Its block, and the part of it
        assertEquals(3, source.failed.get());
    }

    /**
     * The player reads some blocks, one after the other, and waits after each one
     * until nothing else is read ahead: how much is read at once does not depend on
     * who is faster then.
     *
     * @return the position and the length of the reads that it took.
     */
    private List<long[]> readOn(long from, long to) throws Exception {
        return read(LongStream.range(from, to).toArray());
    }

    /**
     * The player reads a block and then the third one after it: the 7 blocks after
     * that one are read at once.
     */
    private List<long[]> readAhead(long from) throws Exception {
        return read(from, from + 3);
    }

    private List<long[]> read(long... numbers) throws Exception {
        waitFor(reader::isIdle);
        synchronized (source) {
            source.reads.clear();
        }
        MediaReader.Place place = reader.goTo(numbers[0] * BLOCK);
        for (long number : numbers) {
            assertEquals(BLOCK, reader.get(place, number * BLOCK, 20000).length);
            waitFor(reader::isIdle);
        }
        synchronized (source) {
            return new ArrayList<>(source.reads);
        }
    }

    /**
     * The player left a damaged part: it is not read ahead there anymore, as each
     * failure may take seconds. It is if the player comes back, and after it.
     */
    @Test
    public void testDamageLeft() throws Exception {
        long from = 100 * BLOCK;
        long to = 104 * BLOCK;
        read(new TestSource(1000 * BLOCK).unreadable(from, to));
        // Each failure takes a second
        AtomicLong time = new AtomicLong(1);
        reader.clock = time::get;
        TestSource.Reads other = source.before;
        source.before = (position, length) -> {
            try {
                other.read(position, length);
            } catch (IOException e) {
                time.addAndGet(1_000_000_000L);
                throw e;
            }
        };
        CountDownLatch failing = new CountDownLatch(1);
        CountDownLatch goOn = new CountDownLatch(1);
        TestSource.Reads slow = source.before;
        source.before = (position, length) -> {
            if (position < to && position + length > from) {
                failing.countDown();
                TestSource.await(goOn);
            }
            slow.read(position, length);
        };
        MediaReader.Place place = reader.goTo(98 * BLOCK);
        assertNotNull(reader.get(place, 98 * BLOCK, 20000));
        TestSource.await(failing);
        place = reader.goTo(500 * BLOCK);
        goOn.countDown();
        for (long number = 500; number < 600; number++) {
            assertNotNull(reader.get(place, number * BLOCK, 20000));
        }
        waitFor(reader::isIdle);
        assertEquals(1, source.failed.get());

        place = reader.goTo(98 * BLOCK);
        assertNotNull(reader.get(place, 98 * BLOCK, 20000));
        waitFor(reader::isIdle);
        assertTrue(source.failed + " failures", source.failed.get() > 1);
        assertEquals(0, reader.get(place, 101 * BLOCK, 0)[0]);
        for (long number = 98; number < 200; number++) {
            assertNotNull(reader.get(place, number * BLOCK, 20000));
        }
        // It is read ahead again also while the player is elsewhere
        synchronized (source) {
            source.reads.clear();
        }
        reader.get(place, 210 * BLOCK, 20000);
        reader.goTo(500 * BLOCK);
        waitFor(reader::isIdle);
        synchronized (source) {
            assertTrue(source.reads.stream().anyMatch(r -> r[0] > 211 * BLOCK && r[0] < 300 * BLOCK));
        }
    }

    /**
     * The player was ended while it waited for a place: what is far away is not
     * reached anymore, and nothing is read ahead there.
     */
    @Test
    public void testPlaceLeft() throws Exception {
        AtomicInteger steps = new AtomicInteger();
        TestSource compressed = new TestSource(40 << 20);
        compressed.approach = position -> {
            if (position < 10 << 20) {
                return 0;
            }
            steps.incrementAndGet();
            sleep(1);
            return position - (10 << 20);
        };
        read(compressed);
        // It goes on while the player is there, also if it does not get it in time
        MediaReader.Place place = reader.goTo(30 << 20);
        assertNull(reader.get(place, 30 << 20, 20));
        int before = steps.get();
        waitFor(() -> steps.get() > before + 20);
        reader.abandon(place);
        waitFor(reader::isIdle);
        assertFalse(isWaiting());
        // Nor is what is asked by others given up
        int after = steps.get();
        new Thread(new FutureTask<>(() -> reader.get(30 << 20, 20000))).start();
        waitFor(() -> steps.get() > after);
        check(1 << 20, 1000);
    }

    /**
     * What can't be read is tried again when the player comes back after some time,
     * as the network may be there again. Not before, nor while it reads on, and
     * after longer if it fails again.
     */
    @Test
    public void testTriedAgainLater() throws Exception {
        long from = 20 * BLOCK;
        long to = 30 * BLOCK;
        TestSource away = new TestSource(60 * BLOCK);
        TestSource.Reads fine = away.before;
        read(away.unreadable(from, to));
        AtomicLong seconds = new AtomicLong(1);
        reader.clock = () -> seconds.get() * 1_000_000_000L;
        MediaReader.Place place = reader.goTo(0);
        check(0, 60 * BLOCK, from, to);
        waitFor(reader::isIdle);
        assertNotNull(reader.getUnreadable());
        int failed = source.failed.get();

        seconds.addAndGet(4);
        comeBack(from, to, failed);
        seconds.addAndGet(2);
        assertEquals(0, reader.get(place, from + BLOCK, 20000)[0]);
        assertEquals(failed, source.failed.get());

        reader.goTo(from);
        check(from, BLOCK, from, to);
        waitFor(reader::isIdle);
        assertTrue(source.failed.get() > failed);
        assertNotNull(reader.getUnreadable());
        failed = source.failed.get();
        seconds.addAndGet(9);
        comeBack(from, to, failed);

        // What is told does not get less because all is to be tried again
        String told = reader.getUnreadable();
        seconds.addAndGet(2);
        reader.goTo(50 * BLOCK);
        check(50 * BLOCK, BLOCK);
        waitFor(reader::isIdle);
        assertEquals(told, reader.getUnreadable());
        // Just for what is really read then
        away.before = fine;
        check(from, BLOCK);
        // A moment after the block is given
        waitFor(reader::isIdle);
        assertFalse(told.equals(reader.getUnreadable()));
        check(0, 60 * BLOCK);
        waitFor(reader::isIdle);
        assertNull(reader.getUnreadable());
        assertEquals(failed, source.failed.get());
    }

    /**
     * All is to be tried again while a damaged block is being read, or while it is
     * seen if the end can be: what is found then is not taken anymore.
     */
    @Test
    public void testTriedAgainWhileReading() throws Exception {
        tryAgainWhileReading(23 * BLOCK);
        reader.close();
        waitFor(() -> source.getOpen() == 0);
        tryAgainWhileReading(60 * BLOCK - UNIT);
    }

    /**
     * @param held
     *            from where on a small read waits until the player came back.
     */
    private void tryAgainWhileReading(long held) throws Exception {
        long from = 20 * BLOCK;
        CountDownLatch reached = new CountDownLatch(1);
        CountDownLatch goOn = new CountDownLatch(1);
        TestSource away = new TestSource(60 * BLOCK);
        TestSource.Reads fine = away.before;
        away.before = (position, length) -> {
            if (position + length > from) {
                if (position >= held && length < BLOCK) {
                    reached.countDown();
                    TestSource.await(goOn);
                }
                throw new IOException("The network path was not found");
            }
        };
        read(away);
        AtomicLong seconds = new AtomicLong(1);
        reader.clock = () -> seconds.get() * 1_000_000_000L;
        MediaReader.Place place = reader.goTo(from);
        Thread player = new Thread(() -> {
            try {
                for (long at = from; reached.getCount() > 0; at += BLOCK) {
                    reader.get(place, at, 20000);
                }
            } catch (IOException e) {
                // Seen below
            }
        });
        player.start();
        TestSource.await(reached);
        seconds.addAndGet(6);
        reader.goTo(from);
        away.before = fine;
        goOn.countDown();
        check(from, 40 * BLOCK);
        waitFor(reader::isIdle);
        assertNull(reader.getUnreadable());
        assertNull(reader.getError());
        player.join(20000);
    }

    /**
     * The player comes back to what could not be read, which is not tried again.
     */
    private void comeBack(long from, long to, int failed) throws Exception {
        reader.goTo(from);
        check(from, BLOCK, from, to);
        waitFor(reader::isIdle);
        assertEquals(failed, source.failed.get());
        assertNotNull(reader.getUnreadable());
    }

    /**
     * Also what was given up to the end.
     */
    @Test
    public void testRestTriedAgainLater() throws Exception {
        int size = 80 * BLOCK + 1000;
        long from = 3 * BLOCK + 2 * UNIT;
        TestSource away = new TestSource(size);
        TestSource.Reads fine = away.before;
        read(away.unreadable(from, Long.MAX_VALUE));
        AtomicLong seconds = new AtomicLong(1);
        reader.clock = () -> seconds.get() * 1_000_000_000L;
        for (int i = 0; i < 2; i++) {
            reader.goTo(0);
            assertNull(reader.getError());
            long position = 0;
            for (byte[] block; (block = get(position)).length > position % BLOCK;) {
                position += block.length - position % BLOCK;
            }
            assertTrue(position + " bytes given", position < size / 2);
            assertNotNull(reader.getError());
            // Else something could fail later than that
            waitFor(reader::isIdle);
            seconds.addAndGet(6);
        }

        away.before = fine;
        seconds.addAndGet(6);
        // Who reads on is at the end
        assertEquals(0, get(70 * BLOCK).length);
        reader.goTo(0);
        check(0, size);
        assertEquals(1000, get(size - 1).length);
        waitFor(reader::isIdle);
        assertNull(reader.getError());
        assertNull(reader.getUnreadable());
    }

    /**
     * A damage up to the end, but small: not told as an error.
     */
    @Test
    public void testEndUnreadable() throws IOException {
        int size = 80 * BLOCK;
        read(new TestSource(size).unreadable(size - 2 * UNIT, size));
        check(0, size, size - 2 * UNIT, size);
        assertNull(reader.getError());
        assertNotNull(reader.getUnreadable());
    }

    /**
     * The storage is gone: told as an error, and tried again later, as it may be
     * there again.
     */
    @Test
    public void testNotOpenedAgain() throws Exception {
        TestSource gone = new TestSource(200 * BLOCK);
        read(gone);
        check(0, 1000);
        TestSource.Reads fine = gone.before;
        gone.openings = 2;
        gone.unreadable(0, Long.MAX_VALUE);
        IOException e = assertThrows(IOException.class, () -> get(150 * BLOCK));
        assertTrue(e.getMessage(), e.getMessage().contains("Image not found"));
        assertTrue(reader.getError(), reader.getError().contains("can't be read anymore"));
        int opened = gone.opened.get();
        assertThrows(IOException.class, () -> get(150 * BLOCK));
        assertEquals(opened, gone.opened.get());

        gone.openings = Integer.MAX_VALUE;
        gone.before = fine;
        reader.retryTime = 0;
        check(150 * BLOCK, 1000);
        assertNull(reader.getError());
    }

    /**
     * The storage is gone, but what was read before can still be played.
     */
    @Test
    public void testKeptAfterAnError() throws Exception {
        TestSource gone = new TestSource(200 * BLOCK);
        read(gone);
        check(0, 3 * BLOCK);
        gone.openings = 0;
        gone.unreadable(0, Long.MAX_VALUE);
        assertThrows(IOException.class, () -> get(150 * BLOCK));
        check(0, 3 * BLOCK);
        assertEquals(0, get(200 * BLOCK).length);
        // Not what is not kept
        assertThrows(IOException.class, () -> get(3 * BLOCK));
        assertNotNull(reader.getError());
        // Nor anything after it was closed
        reader.close();
        assertThrows(IOException.class, () -> get(0));
        assertThrows(IOException.class, () -> get(200 * BLOCK));
    }

    @Test
    public void testNotOpened() {
        TestSource missing = new TestSource(1000);
        missing.openings = 0;
        read(missing);
        IOException e = assertThrows(IOException.class, () -> reader.getSize());
        assertTrue(e.getMessage(), e.getMessage().contains("Image not found"));
        assertTrue(reader.getError().contains("Image not found"));
    }

    /**
     * Also an error that is not an exception.
     */
    @Test
    public void testErrorOpening() {
        TestSource broken = new TestSource(1000);
        broken.beforeOpening = () -> {
            throw new NoClassDefFoundError("some/Library");
        };
        read(broken);
        IOException e = assertThrows(IOException.class, () -> reader.getSize());
        assertTrue(e.getMessage(), e.getMessage().contains("some/Library"));
        assertTrue(reader.getError(), reader.getError().contains("some/Library"));
    }

    @Test
    public void testEmptyFile() {
        read(new TestSource(0));
        IOException e = assertThrows(IOException.class, () -> reader.getSize());
        assertEquals(Messages.getString("MediaPlayer.EmptyFile"), e.getMessage());
    }

    /**
     * The errors, not just the exceptions: else the file would seem to end, or its
     * thread would be gone and nothing would be told.
     */
    @Test
    public void testErrors() throws IOException {
        for (Throwable error : new Throwable[] { new StackOverflowError(), new AssertionError("Never"),
                new IllegalStateException("Broken stream"), new InternalError("Unsafe memory access") }) {
            TestSource broken = new TestSource(10 * BLOCK);
            broken.before = (position, length) -> {
                if (position < 2 * BLOCK && position + length > 2 * BLOCK - UNIT) {
                    TestSource.<RuntimeException>sneakyThrow(error);
                }
            };
            read(broken);
            check(0, 10 * BLOCK, 2 * BLOCK - UNIT, 2 * BLOCK);
            assertTrue(reader.getUnreadable(), reader.getUnreadable().contains(error.getClass().getSimpleName()));
            reader.close();
        }
    }

    @Test
    public void testOutOfMemory() throws IOException {
        AtomicInteger errors = new AtomicInteger(1);
        TestSource once = new TestSource(10 * BLOCK);
        once.before = (position, length) -> {
            if (position + length > BLOCK && errors.getAndDecrement() > 0) {
                throw new OutOfMemoryError("Java heap space");
            }
        };
        read(once);
        check(0, 10 * BLOCK);
        assertNull(reader.getUnreadable());
        reader.close();

        TestSource always = new TestSource(10 * BLOCK);
        always.before = (position, length) -> {
            throw new OutOfMemoryError("Java heap space");
        };
        read(always);
        assertThrows(IOException.class, () -> get(0));
        assertTrue(reader.getError(), reader.getError().contains("OutOfMemoryError"));
    }

    /**
     * Closed while it is read: who waits is told at once, and the stream is closed
     * by the thread that reads it, when it can, without reading more.
     */
    @Test
    public void testCloseWhileReading() throws Exception {
        CountDownLatch reading = new CountDownLatch(1);
        CountDownLatch goOn = new CountDownLatch(1);
        TestSource slow = new TestSource(100 * BLOCK);
        slow.before = (position, length) -> {
            reading.countDown();
            TestSource.await(goOn);
        };
        read(slow);
        AtomicReference<Throwable> told = new AtomicReference<>();
        Thread waiting = new Thread(() -> {
            try {
                reader.get(0, 20000);
            } catch (Throwable e) {
                told.set(e);
            }
        });
        waiting.start();
        TestSource.await(reading);
        reader.close();
        waiting.join(20000);
        assertTrue(String.valueOf(told.get()), told.get() instanceof IOException);
        assertEquals(1, source.getOpen());
        goOn.countDown();
        waitFor(() -> source.getOpen() == 0);
        int reads = source.getReads();
        Thread.sleep(100);
        assertEquals(reads, source.getReads());
        assertThrows(IOException.class, () -> reader.get(0, 1000));
        assertThrows(IOException.class, () -> reader.getSize());
    }

    /**
     * The item is slow to read: who waits may do something else meanwhile.
     */
    @Test
    public void testNotReadInTime() throws Exception {
        CountDownLatch goOn = new CountDownLatch(1);
        TestSource slow = new TestSource(100 * BLOCK);
        slow.before = (position, length) -> TestSource.await(goOn);
        read(slow);
        assertNull(reader.get(5 * BLOCK, 50));
        assertNull(reader.get(5 * BLOCK, 0));
        long waited = reader.getWaitedTime();
        assertTrue(waited + " ms", waited >= 45 && waited < 5000);
        goOn.countDown();
        check(5 * BLOCK, 1000);
    }

    /**
     * Less content than told by the stream, as in some damaged files.
     */
    @Test
    public void testShorterThanTold() throws IOException {
        TestSource shorter = new TestSource(5 * BLOCK + 100);
        shorter.toldSize = 9 * BLOCK;
        read(shorter);
        assertEquals(9 * BLOCK, reader.getSize());
        check(0, 5 * BLOCK + 100);
        assertEquals(100, get(5 * BLOCK).length);
        assertEquals(0, get(6 * BLOCK).length);
        assertNull(reader.getError());
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        try (InputStream in = reader.newInputStream()) {
            in.transferTo(all);
        }
        assertArrayEquals(source.data, all.toByteArray());
    }

    /**
     * A stream that gives nothing, without telling an error nor its end.
     */
    @Test(timeout = 60000)
    public void testNothingRead() throws IOException {
        TestSource nothing = new TestSource(3 * BLOCK);
        nothing.before = (position, length) -> {
            if (position + length > 2 * BLOCK && position < 2 * BLOCK + UNIT) {
                throw new PartialRead(0);
            }
        };
        read(nothing.withPartialReads());
        check(0, 2 * BLOCK);
        check(2 * BLOCK + UNIT, BLOCK - UNIT);
        assertTrue(reader.getUnreadable(), reader.getUnreadable().contains("Nothing was read"));
    }

    /**
     * Less bytes than asked are given.
     */
    static final class PartialRead extends IOException {
        final int length;

        PartialRead(int length) {
            this.length = length;
        }
    }

    /**
     * Waits until there is nothing else to be read.
     */
    private void waitForRest() throws InterruptedException {
        waitFor(() -> reader.isIdle());
    }

    /**
     * What comes after the place where the player is is read before it is asked,
     * more as it goes on, but not without limit.
     */
    @Test
    public void testReadAhead() throws Exception {
        read(new TestSource(40 << 20), 8 << 20);
        MediaReader.Place place = reader.goTo(0);
        assertNotNull(reader.get(place, 0, 20000));
        waitForRest();
        long first = source.getBytesRead();
        assertTrue(first + " bytes at first", first > BLOCK && first <= 6 * BLOCK);
        // It is there when it is asked
        assertNotNull(reader.get(place, first - 1, 0));
        long position = 0;
        while (position < 20 << 20) {
            assertNotNull(reader.get(place, position, 20000));
            position += BLOCK;
        }
        waitForRest();
        long ahead = source.getBytesRead() - position;
        assertTrue(ahead + " bytes ahead", ahead >= 2 << 20 && ahead <= 5 << 20);
        assertTrue(reader.getKept() + " bytes kept", reader.getKept() <= 8 << 20);
        checkReadOnce();
        assertEquals(1, source.opened.get());
    }

    private void checkReadOnce() {
        long[] times = new long[source.data.length / BLOCK + 1];
        synchronized (source) {
            for (long[] r : source.reads) {
                for (long at = r[0]; at < r[0] + r[1]; at += BLOCK) {
                    times[(int) (at / BLOCK)]++;
                }
            }
        }
        for (int i = 0; i < times.length; i++) {
            assertTrue("Block " + i + " read " + times[i] + " times", times[i] <= 1);
        }
    }

    /**
     * Audio and video that are not stored next to each other: the player goes from
     * one to the other all the time, and takes more than it needs each time. Nothing
     * is read twice.
     */
    @Test
    public void testFromOnePlaceToAnother() throws Exception {
        read(new TestSource(60 << 20), 16 << 20);
        long video = 0;
        long audio = 50 << 20;
        for (int i = 0; i < 200; i++) {
            MediaReader.Place place = reader.goTo(video);
            for (long at = video; at < video + (4 << 20); at += BLOCK) {
                assertNotNull(reader.get(place, at, 20000));
            }
            video += 40000;
            place = reader.goTo(audio);
            assertNotNull(reader.get(place, audio, 20000));
            audio += 5000;
        }
        waitForRest();
        checkReadOnce();
        // 8 MB of the video, what is taken after it, 1 MB of the audio and a bit ahead
        assertTrue(source.getBytesRead() + " bytes read", source.getBytesRead() < 15 << 20);
    }

    /**
     * What was read ahead of a place is still there when the player comes back to
     * it, whatever it read elsewhere, and is not read again and again meanwhile.
     */
    @Test
    public void testReadAheadIsKept() throws Exception {
        read(new TestSource(40 << 20), 4 << 20);
        assertNotNull(reader.get(reader.goTo(0), 0, 20000));
        waitForRest();
        MediaReader.Place place = reader.goTo(10 << 20);
        for (long at = 10 << 20; at < 25 << 20; at += BLOCK) {
            assertNotNull(reader.get(place, at, 20000));
        }
        waitForRest();
        assertNotNull(reader.get(reader.goTo(BLOCK), BLOCK, 0));
        checkReadOnce();
    }

    /**
     * A place where the player was long ago takes no part of the memory.
     */
    @Test
    public void testOldPlaces() throws Exception {
        read(new TestSource(40 << 20), 4 << 20);
        assertNotNull(reader.get(reader.goTo(0), 0, 20000));
        for (long at = 10 << 20; at < 30 << 20; at += 1 << 20) {
            MediaReader.Place place = reader.goTo(at);
            for (long i = at; i < at + (1 << 20); i += BLOCK) {
                assertNotNull(reader.get(place, i, 20000));
            }
        }
        waitForRest();
        assertNull(reader.get(BLOCK, 0));
        checkReadOnce();
    }

    /**
     * Sectors that can't be read in the middle of large reads: only they are given
     * up, after a few failures.
     */
    @Test(timeout = 60000)
    public void testReadAheadOverDamage() throws Exception {
        long from = (8 << 20) + 3 * BLOCK + UNIT;
        read(new TestSource(20 << 20).unreadable(from, from + UNIT), 16 << 20);
        // All is fast
        reader.clock = () -> 1;
        MediaReader.Place place = reader.goTo(0);
        for (long at = 0; at < 20 << 20; at += BLOCK) {
            byte[] block = reader.get(place, at, 20000);
            assertNotNull(block);
            for (int i = 0; i < BLOCK; i++) {
                byte expected = at + i >= from && at + i < from + UNIT ? 0 : source.data[(int) at + i];
                if (block[i] != expected) {
                    assertEquals("At " + (at + i), expected, block[i]);
                }
            }
        }
        // A large read, a block and a part
        assertTrue(source.failed + " failures", source.failed.get() <= 4);
        synchronized (source) {
            assertTrue(source.reads.stream().anyMatch(r -> r[1] == MediaReader.MAX_READ));
        }
        assertNull(reader.getError());
    }

    /**
     * With little memory nothing is read in circles.
     */
    @Test
    public void testLittleMemory() throws Exception {
        read(new TestSource(20 << 20), 8 * BLOCK);
        for (long position = 0; position < 20 << 20; position += 10 * BLOCK) {
            MediaReader.Place place = reader.goTo(position);
            assertNotNull(reader.get(place, position, 20000));
            assertTrue(reader.getKept() <= 8 * BLOCK);
        }
        waitForRest();
        int reads = source.getReads();
        Thread.sleep(200);
        assertEquals(reads, source.getReads());
    }

    /**
     * What the player waits for is read before what is only read ahead.
     */
    @Test
    public void testWaitedForFirst() throws Exception {
        CountDownLatch reached = new CountDownLatch(1);
        CountDownLatch goOn = new CountDownLatch(1);
        TestSource slow = new TestSource(40 << 20);
        slow.before = (position, length) -> {
            if (position > 0) {
                reached.countDown();
                TestSource.await(goOn);
            }
        };
        read(slow, 16 << 20);
        reader.goTo(0);
        // What is after it is being read
        TestSource.await(reached);
        long far = 30 << 20;
        FutureTask<byte[]> found = new FutureTask<>(() -> reader.get(reader.goTo(far), far, 20000));
        Thread player = new Thread(found);
        player.start();
        waitFor(() -> player.getState() == Thread.State.TIMED_WAITING);
        goOn.countDown();
        assertNotNull(found.get(20, TimeUnit.SECONDS));
        synchronized (source) {
            assertEquals(0, source.reads.get(0)[0]);
            assertEquals(BLOCK, source.reads.get(1)[0]);
            assertEquals(far, source.reads.get(2)[0]);
            // Its start alone: the rest may not be needed
            assertEquals(BLOCK, source.reads.get(2)[1]);
        }
    }

    /**
     * Many small reads would take long where each one takes long, and a large one
     * would hold the next seek where there is little throughput.
     */
    @Test
    public void testSizeOfReads() throws Exception {
        TestSource latency = new TestSource(40 << 20);
        latency.before = (position, length) -> sleep(5);
        read(latency, 32 << 20);
        MediaReader.Place place = reader.goTo(0);
        for (long at = 0; at < 20 << 20; at += BLOCK) {
            assertNotNull(reader.get(place, at, 20000));
        }
        waitForRest();
        assertTrue(source.getReads() + " reads", source.getReads() < 60);
        reader.close();

        TestSource throughput = new TestSource(40 << 20);
        // 2 MB/s
        throughput.before = (position, length) -> sleep(length / 2048);
        read(throughput, 32 << 20);
        place = reader.goTo(0);
        for (long at = 0; at < 3 << 20; at += BLOCK) {
            assertNotNull(reader.get(place, at, 20000));
        }
        synchronized (source) {
            long last = source.reads.get(source.reads.size() - 1)[1];
            assertTrue(last + " bytes at once", last <= 2 * BLOCK);
        }
    }

    /**
     * A compressed file is read up to a position step by step: given up if something
     * else is needed, or if it is closed.
     */
    @Test
    public void testLongSkipGivenUp() throws Exception {
        TestSource compressed = new TestSource(40 << 20);
        AtomicInteger steps = new AtomicInteger();
        compressed.approach = position -> {
            if (position < 10 << 20) {
                return 0;
            }
            sleep(5);
            steps.incrementAndGet();
            return position - (10 << 20);
        };
        read(compressed);
        assertNull(reader.get(30 << 20, 50));
        // One waits for it, and another for something else
        Thread waiting = new Thread(() -> assertThrows(IOException.class, () -> reader.get(30 << 20, 20000)));
        waiting.start();
        // The last one that asks is the first one served
        waitFor(() -> waiting.getState() == Thread.State.TIMED_WAITING);
        int before = steps.get();
        waitFor(() -> steps.get() > before + 2);
        check(1 << 20, 1000);
        reader.close();
        waiting.join(20000);
        assertFalse(waiting.isAlive());
        waitFor(() -> source.getOpen() == 0);
        int last = steps.get();
        Thread.sleep(50);
        assertEquals(last, steps.get());
    }

    /**
     * All that comes before a place of a compressed file must be read: the last of
     * it is kept, as a search goes back from there.
     */
    @Test
    public void testKeptBeforeInCompressedFile() throws Exception {
        AtomicLong inflated = new AtomicLong();
        TestSource compressed = new TestSource(60 << 20) {
            @Override
            public SeekableInputStream getDirectInputStream() {
                opened.incrementAndGet();
                return new ReopenedSeekableInputStream(() -> new ByteArrayInputStream(data) {
                    @Override
                    public synchronized int read(byte[] b, int off, int len) {
                        int n = super.read(b, off, len);
                        inflated.addAndGet(Math.max(0, n));
                        return n;
                    }
                }, data.length) {
                    @Override
                    public void close() throws IOException {
                        super.close();
                        closed.incrementAndGet();
                    }
                };
            }
        };
        // Half of what is kept, also if it is not a whole number of blocks
        read(compressed, 33 * BLOCK);
        long at = 500L * BLOCK;
        check(at, 100);
        long before = inflated.get();
        for (int k = 1; k <= 16; k++) {
            check(at - k * BLOCK, BLOCK);
        }
        assertEquals(before, inflated.get());
        // Not what is further back
        check(at - 17 * BLOCK, BLOCK);
        assertTrue(inflated.get() - before > at / 2);
        reader.close();
        waitFor(() -> source.getOpen() == 0);

        // From where the stream was, if it is nearer than that
        inflated.set(0);
        read(compressed, 32 << 20);
        check(0, 100);
        check(10 << 20, 100);
        check(5 << 20, BLOCK);
        assertTrue(inflated + " bytes", inflated.get() < 11 << 20);
        assertEquals(2, source.opened.get());
    }

    /**
     * What comes before a place is not read to its end either if something else is
     * needed first.
     */
    @Test
    public void testPartBeforeGivenUp() throws Exception {
        TestSource compressed = new TestSource(60 << 20);
        AtomicInteger asked = new AtomicInteger();
        AtomicInteger slowReads = new AtomicInteger();
        CountDownLatch goOn = new CountDownLatch(1);
        compressed.approach = position -> position > 20 << 20 && asked.getAndIncrement() == 0 ? 30 << 20 : 0;
        compressed.before = (position, length) -> {
            if (position > 20 << 20) {
                slowReads.incrementAndGet();
                TestSource.await(goOn);
            }
        };
        read(compressed, 32 << 20);
        FutureTask<byte[]> far = new FutureTask<>(() -> reader.get(40 << 20, 20000));
        new Thread(far).start();
        waitFor(() -> slowReads.get() > 0);
        FutureTask<byte[]> other = new FutureTask<>(() -> reader.get(1 << 20, 20000));
        Thread thread = new Thread(other);
        thread.start();
        waitFor(() -> thread.getState() == Thread.State.TIMED_WAITING);
        goOn.countDown();
        assertNotNull(other.get(20, TimeUnit.SECONDS));
        assertNotNull(far.get(20, TimeUnit.SECONDS));
        synchronized (source) {
            // Right after the one that was being done
            assertTrue(source.reads.get(0)[0] > 20 << 20);
            assertEquals(1 << 20, source.reads.get(1)[0]);
        }
    }

    /**
     * What others read of the item, as its header, is what is read for the player,
     * who does not wait for it.
     */
    @Test
    public void testStreamForOthers() throws Exception {
        CountDownLatch goOn = new CountDownLatch(1);
        TestSource slow = new TestSource(30 * BLOCK);
        slow.before = (position, length) -> {
            if (position + length > 20 * BLOCK) {
                TestSource.await(goOn);
            }
        };
        read(slow);
        try (SeekableInputStream in = reader.newInputStream()) {
            assertEquals(source.data.length, in.size());
            assertNotNull(reader.get(reader.goTo(0), 0, 20000));
            in.seek(5);
            assertArrayEquals(Arrays.copyOfRange(source.data, 5, 105), in.readNBytes(100));
            assertEquals(105, in.position());
            assertThrows(IOException.class, () -> in.seek(-1));

            in.seek(25 * BLOCK);
            FutureTask<Integer> other = new FutureTask<>(in::read);
            Thread thread = new Thread(other);
            thread.start();
            waitFor(() -> thread.getState() == Thread.State.TIMED_WAITING);
            assertFalse(isWaiting());
            goOn.countDown();
            assertEquals(source.data[25 * BLOCK] & 0xFF, (int) other.get(20, TimeUnit.SECONDS));
            in.seek(source.data.length);
            assertEquals(-1, in.read());
        }
        assertEquals(1, source.opened.get());
    }

    /**
     * The time that the player waited goes on while it waits, also for a read that
     * does not return. Just the last place where it came counts.
     */
    @Test
    public void testWaitedTime() throws Exception {
        long slowAt = 20 << 20;
        CountDownLatch reached = new CountDownLatch(1);
        CountDownLatch goOn = new CountDownLatch(1);
        TestSource slow = new TestSource(40 << 20);
        slow.before = (position, length) -> {
            if (position + length > slowAt) {
                reached.countDown();
                TestSource.await(goOn);
            }
        };
        read(slow, 16 << 20);
        assertNotNull(reader.get(reader.goTo(0), 0, 20000));
        assertFalse(isWaiting());
        FutureTask<byte[]> old = new FutureTask<>(() -> reader.get(reader.goTo(slowAt), slowAt, 20000));
        new Thread(old).start();
        TestSource.await(reached);
        waitFor(() -> reader.getWaitedTime() >= 100);
        assertTrue(isWaiting());

        // It comes back to what is kept
        MediaReader.Place place = reader.goTo(0);
        assertNotNull(reader.get(place, 0, 0));
        assertFalse(isWaiting());
        // And to what is not, which it does not get in time
        MediaReader.Place other = reader.goTo(slowAt + BLOCK);
        assertNull(reader.get(other, slowAt + BLOCK, 10));
        assertTrue(isWaiting());
        reader.leave(place);
        assertTrue(isWaiting());
        reader.leave(other);
        assertFalse(isWaiting());

        goOn.countDown();
        assertEquals(source.data[(int) slowAt], old.get(20, TimeUnit.SECONDS)[0]);
        assertNotNull(reader.get(other, slowAt + BLOCK, 20000));
        assertFalse(isWaiting());
    }

    private boolean isWaiting() throws InterruptedException {
        long waited = reader.getWaitedTime();
        Thread.sleep(30);
        return reader.getWaitedTime() > waited;
    }

    /**
     * Read from several threads at once: the stream still has just one.
     */
    @Test
    public void testManyReaders() throws Exception {
        read(new TestSource(60 * BLOCK), 8 * BLOCK);
        AtomicReference<Throwable> error = new AtomicReference<>();
        Thread[] threads = new Thread[8];
        for (int i = 0; i < threads.length; i++) {
            int seed = i;
            threads[i] = new Thread(() -> {
                Random random = new Random(seed);
                try {
                    for (int j = 0; j < 200; j++) {
                        int position = random.nextInt(source.data.length - 200);
                        byte[] block = get(position);
                        int offset = position % BLOCK;
                        int n = Math.min(100, block.length - offset);
                        assertArrayEquals(Arrays.copyOfRange(source.data, position, position + n),
                                Arrays.copyOfRange(block, offset, offset + n));
                    }
                } catch (Throwable e) {
                    error.set(e);
                }
            });
            threads[i].start();
        }
        for (Thread thread : threads) {
            thread.join();
        }
        assertNull(error.get());
        assertEquals(1, source.opened.get());
    }
}
