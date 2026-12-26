package iped.viewers.mplayer;

import java.io.File;
import java.io.IOException;
import java.nio.channels.SeekableByteChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongUnaryOperator;

import iped.io.IStreamSource;
import iped.io.SeekableInputStream;

/**
 * An item in memory that does what a test wants when it is read, and notices if
 * it is not used as it should: by several threads at once, or after it was
 * closed.
 */
class TestSource implements IStreamSource {

    /**
     * What happens before some bytes are read.
     */
    interface Reads {

        void read(long position, int length) throws IOException;
    }

    final byte[] data;
    final AtomicInteger opened = new AtomicInteger();
    final AtomicInteger closed = new AtomicInteger();
    final AtomicInteger failed = new AtomicInteger();
    final AtomicInteger misused = new AtomicInteger();
    // Position and length of each read, in order
    final List<long[]> reads = new ArrayList<>();
    volatile Reads before = (position, length) -> {
        // Nothing
    };
    volatile Runnable beforeOpening = () -> {
        // Nothing
    };
    // What must be read before a position is
    volatile LongUnaryOperator approach = position -> 0;
    // Opening fails from this time on
    volatile int openings = Integer.MAX_VALUE;
    // The size told, if it is not the one of the data
    volatile long toldSize = -1;
    private boolean partial;

    TestSource(int size) {
        data = new byte[size];
        for (int i = 0; i < size; i++) {
            // Never 0, given for what can't be read
            data[i] = (byte) (i * 31 % 251 + 1);
        }
    }

    TestSource(byte[] data) {
        this.data = data;
    }

    /**
     * Reads that touch some bytes fail as a whole, as those of disks do.
     */
    TestSource unreadable(long from, long to) {
        Reads other = before;
        before = (position, length) -> {
            other.read(position, length);
            if (position < to && position + length > from) {
                throw new IOException("Bad sector");
            }
        };
        return this;
    }

    /**
     * A {@link MediaReaderTest.PartialRead} makes a read give less bytes.
     */
    TestSource withPartialReads() {
        partial = true;
        return this;
    }

    /**
     * Throws what may not be declared, as what broken streams throw.
     */
    @SuppressWarnings("unchecked")
    static <T extends Throwable> void sneakyThrow(Throwable e) throws T {
        throw (T) e;
    }

    int getOpen() {
        return opened.get() - closed.get();
    }

    synchronized int getReads() {
        return reads.size();
    }

    synchronized long getBytesRead() {
        return reads.stream().mapToLong(r -> r[1]).sum();
    }

    static void await(CountDownLatch latch) throws IOException {
        try {
            if (!latch.await(20, TimeUnit.SECONDS)) {
                throw new IOException("Timeout of the test");
            }
        } catch (InterruptedException e) {
            throw new AssertionError("Interrupted: it could close a channel used by others", e);
        }
    }

    @Override
    public SeekableInputStream getSeekableInputStream() {
        throw new AssertionError("Must be read directly, without temporary files");
    }

    @Override
    public SeekableByteChannel getSeekableByteChannel() {
        throw new UnsupportedOperationException();
    }

    @Override
    public File getTempFile() {
        throw new AssertionError("No temporary files");
    }

    @Override
    public SeekableInputStream getDirectInputStream() throws IOException {
        if (opened.incrementAndGet() >= openings) {
            closed.incrementAndGet();
            throw new IOException("Image not found");
        }
        try {
            beforeOpening.run();
        } catch (Error e) {
            closed.incrementAndGet();
            throw e;
        }
        return new Stream();
    }

    private final class Stream extends SeekableInputStream {
        private final AtomicInteger users = new AtomicInteger();
        private long position;
        private boolean isClosed;

        private void enter() {
            if (users.getAndIncrement() != 0 || isClosed) {
                misused.incrementAndGet();
            }
        }

        @Override
        public void seek(long pos) {
            enter();
            position = pos;
            users.decrementAndGet();
        }

        @Override
        public long approach(long pos) {
            enter();
            try {
                return approach.applyAsLong(pos);
            } finally {
                users.decrementAndGet();
            }
        }

        @Override
        public long position() {
            return position;
        }

        @Override
        public long size() {
            return toldSize >= 0 ? toldSize : data.length;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : one[0] & 0xFF;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            enter();
            boolean ok = false;
            try {
                int n = (int) Math.min(len, data.length - position);
                if (n <= 0) {
                    ok = true;
                    return -1;
                }
                try {
                    before.read(position, n);
                } catch (MediaReaderTest.PartialRead e) {
                    if (!partial) {
                        throw e;
                    }
                    n = e.length;
                }
                System.arraycopy(data, (int) position, b, off, n);
                synchronized (TestSource.this) {
                    reads.add(new long[] { position, n });
                }
                position += n;
                ok = true;
                return n;
            } finally {
                if (!ok) {
                    failed.incrementAndGet();
                }
                users.decrementAndGet();
            }
        }

        @Override
        public void close() {
            enter();
            isClosed = true;
            closed.incrementAndGet();
            users.decrementAndGet();
        }
    }
}
