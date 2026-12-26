package iped.viewers.mplayer;

import java.io.EOFException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.io.IStreamSource;
import iped.io.SeekableInputStream;
import iped.viewers.localization.Messages;

/**
 * Reads an item for the media player, in a thread of its own, the only one that
 * uses the stream of the item. It is opened once and closed by that thread: it
 * may be slow to open, and compressed files would be read again from their
 * start.
 * <p>
 * MPlayer reads in the thread that decodes, and asks again for what it needs
 * after each seek: many times per second if audio and video are not stored next
 * to each other. So the last blocks read are kept, and what comes after the
 * places where it reads is read ahead, in larger pieces if the item is fast to
 * read. How much is kept has a limit.
 * <p>
 * What can't be read is read again in small parts, with the stream opened
 * again. Those that still can't be read are given as zeros, as damaged sectors
 * usually are, so that what comes after them can be played: see
 * {@link UnreadableParts}. It is an error if the stream can't be opened again,
 * or if nothing can be read up to the end. All is tried again when the player
 * comes back later, as a disk or a network may be there again.
 */
final class MediaReader {

    private static final Logger LOGGER = LoggerFactory.getLogger(MediaReader.class);

    /**
     * Size of the blocks kept, in bytes. A place is first read in blocks of this
     * size, as what comes after them may not be needed.
     */
    static final int BLOCK = 1 << 16;

    /**
     * Most bytes read at once.
     */
    static final int MAX_READ = 1 << 20;

    /**
     * Most bytes kept, and the part of the memory of the application that they may
     * take, if less.
     */
    private static final int MAX_KEPT = 32 << 20;
    private static final int MEMORY_PART = 16;

    /**
     * Bytes read ahead of a place, at first and at most. They are more as it is
     * read on, while half of them are read in less than this time, in nanoseconds.
     * FFmpeg reads MP4 files in pieces of two seconds, up to 16 MB.
     */
    private static final int FIRST_AHEAD = 1 << 18;
    private static final int MAX_AHEAD = 16 << 20;
    private static final long AHEAD_TIME = 5_000_000_000L;

    /**
     * Most places read at the same time, and number of others read after which a
     * place is not read ahead anymore.
     */
    private static final int MAX_PLACES = 4;
    private static final int STALE = 8;

    /**
     * Time of a read, in nanoseconds, below which more is read at once, and above
     * which it is less: a seek waits for the end of what is being read ahead.
     */
    private static final long FAST_READ = 40_000_000;
    private static final long SLOW_READ = 80_000_000;

    /**
     * Reads in a row that give no bytes, from a stream with a problem, taken as an
     * error.
     */
    private static final int MAX_EMPTY_READS = 1000;

    /**
     * When nothing was read after so many failures, and in so many bytes, it is
     * seen if the end of the item can be read.
     */
    private static final int REST_FAILURES = 6;
    private static final int REST_LENGTH = 1 << 20;

    /**
     * Most times that the wait before what can't be read is tried again is doubled.
     */
    private static final int MAX_RETRIES = 5;

    /**
     * Most bytes kept of what must be read before a place, in compressed files, and
     * read of it at once.
     */
    private static final int MAX_BEFORE = 16 << 20;
    private static final int READ_BEFORE = 1 << 18;

    private static final byte[] NOTHING = new byte[0];

    /**
     * A place of the item that the player reads on. Guarded by the reader.
     */
    static final class Place {
        // Where the player came to it for the last time, and where it is now
        private long start;
        private long position;
        // Bytes read ahead, and to be read at once
        private int ahead = FIRST_AHEAD;
        private int unit = BLOCK;
        // Where and when more started to be read ahead
        private long grownAt;
        private long grownTime = System.nanoTime();
        // Number of times that the player came to some place, at the last one
        private int visit;
        // If the last read for it failed
        private boolean failed;

        private Place(long position) {
            grownAt = position;
        }
    }

    /**
     * What is to be read, or a length of 0 to just open the item.
     */
    private record Work(long position, int length, Place place) {
    }

    private final IStreamSource source;
    private final String name;
    private final int maxBlocks;

    /**
     * Time after an error, in milliseconds, from which the item is tried again when
     * it is asked for: e.g. the disk may be there again. Shorter in tests.
     */
    volatile long retryTime = 5000;

    /**
     * The time in nanoseconds, to know when that is and how long the reads take.
     * Another one in tests.
     */
    volatile LongSupplier clock = System::nanoTime;

    // Of the thread that reads
    private int readSize = MAX_READ;
    private final UnreadableParts unreadable = new UnreadableParts();
    // From where to where some part can't be read, not known which: read block by
    // block
    private volatile long suspectStart;
    private volatile long suspectEnd;
    private long checkedRun = -1;

    // What is told about the parts given as zeros
    private volatile String firstError;
    private volatile long unreadableBytes;

    // Guarded by this
    private final LinkedHashMap<Long, byte[]> blocks = new LinkedHashMap<>(16, 0.75f, true);
    private final List<Place> places = new ArrayList<>();
    // Numbers of the blocks waited for, the last one asked at the end
    private final List<Long> waited = new ArrayList<>();
    private int visits;
    private long size = -1;
    // Where what can be given ends, and why, if it is before the end of the item
    private long end = -1;
    private String endError;
    // The blocks kept that have zeros for what can't be read, when the last read of
    // that failed, or 0, how often all was tried again, and if what is known of it
    // must be forgotten for that
    private final Set<Long> damaged = new HashSet<>();
    private long damagedAt;
    private int retries;
    private boolean forget;
    // Why nothing can be read
    private String error;
    private long errorTime;
    private boolean closed;
    // The thread that reads, and if it is gone
    private final Worker worker;
    private boolean ended;
    // Who waits for the item, since when, and the time waited before. Just the last
    // who came: an old connection may wait for what is never read
    private Object waiter;
    private long waitingSince;
    private long waitedTime;

    /**
     * Starts to read an item.
     */
    MediaReader(IStreamSource source, String name) {
        this(source, name, Math.min(MAX_KEPT, Runtime.getRuntime().maxMemory() / MEMORY_PART));
    }

    /**
     * @param maxKept
     *            most bytes kept.
     */
    MediaReader(IStreamSource source, String name, long maxKept) {
        this.source = source;
        this.name = name;
        maxBlocks = (int) Math.max(8, maxKept / BLOCK);
        worker = new Worker();
        worker.start();
    }

    // Called by those who need the item

    /**
     * @return the size of the item, in bytes. Waits until it is opened.
     */
    synchronized long getSize() throws IOException {
        Object who = new Object();
        try {
            while (true) {
                check();
                if (size >= 0) {
                    return size;
                }
                startWaiting(who);
                wait();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException();
        } finally {
            stopWaiting(who);
        }
    }

    /**
     * The player comes to a place, to read on from it.
     */
    synchronized Place goTo(long position) {
        tryAgain();
        visits++;
        stopWaiting(waiter);
        Place place = null;
        long distance = Long.MAX_VALUE;
        for (Place p : places) {
            long d = Math.max(0, position - p.position);
            if (position >= p.start && d <= p.ahead && d < distance) {
                place = p;
                distance = d;
            }
        }
        if (place == null) {
            place = new Place(position);
            if (places.size() >= MAX_PLACES) {
                places.remove(places.size() - 1);
            }
        } else {
            places.remove(place);
            if (position < place.position) {
                // It took more than it used, to come back here: just what is after all
                // that is read ahead, as much as it goes on each time
                place.ahead = (int) Math.max(FIRST_AHEAD, Math.min(place.ahead, (position - place.start) * 8));
                place.grownAt = Math.max(place.grownAt, place.position);
                place.grownTime = System.nanoTime();
            }
        }
        // The last one used first
        places.add(0, place);
        place.visit = visits;
        place.start = position;
        move(place, position);
        return place;
    }

    /**
     * The player comes to some place: after a while, what can't be read is read
     * again if it is needed. The wait is longer each time, as failures may take
     * seconds.
     */
    private void tryAgain() {
        if (damagedAt == 0 || clock.getAsLong() - damagedAt < (retryTime << retries) * 1_000_000) {
            return;
        }
        damagedAt = 0;
        retries = Math.min(MAX_RETRIES, retries + 1);
        forget = true;
        blocks.keySet().removeAll(damaged);
        damaged.clear();
        if (endError != null) {
            // The last block, cut there, was one of them
            end = size;
            endError = null;
        }
    }

    private void move(Place place, long position) {
        place.position = position;
        if (position - place.grownAt >= place.ahead / 2) {
            long now = System.nanoTime();
            if (now - place.grownTime < AHEAD_TIME) {
                place.ahead = Math.min(MAX_AHEAD, place.ahead * 2);
            }
            place.grownAt = position;
            place.grownTime = now;
        }
        notifyAll();
    }

    /**
     * The player does not wait for a place anymore: its connection ended.
     */
    synchronized void leave(Place place) {
        stopWaiting(place);
    }

    /**
     * The player was ended while it waited for a place: nothing is read for it
     * anymore, as each failure may take seconds, and a place far away in a
     * compressed file too.
     */
    synchronized void abandon(Place place) {
        stopWaiting(place);
        places.remove(place);
    }

    byte[] get(long position, long timeout) throws IOException {
        return get(null, position, timeout);
    }

    /**
     * Waits for the block that has a position.
     *
     * @param place
     *            that has it, or null.
     * @param timeout
     *            most time to wait, in milliseconds.
     * @return the block, which ends before the position if the item does; or null if
     *         it was not read in time.
     * @throws IOException
     *             if it can't be read, or the item was closed.
     */
    synchronized byte[] get(Place place, long position, long timeout) throws IOException {
        Long number = position / BLOCK;
        long deadline = System.nanoTime() + timeout * 1_000_000;
        if (place != null) {
            move(place, position);
        }
        Object who = place != null ? place : this;
        boolean waiting = false;
        boolean inTime = true;
        try {
            while (true) {
                checkOpen();
                if (size >= 0) {
                    if (position >= end) {
                        return NOTHING;
                    }
                    byte[] block = blocks.get(number);
                    if (block != null) {
                        return block;
                    }
                }
                // After an error, what is kept is still given
                check();
                long left = deadline - System.nanoTime();
                if (left <= 0) {
                    // It may go on waiting later
                    inTime = false;
                    return null;
                }
                if (!waiting) {
                    waiting = true;
                    waited.add(number);
                    notifyAll();
                }
                // Not what others read of the item while the player does
                if (place == null ? places.isEmpty() : places.indexOf(place) == 0) {
                    startWaiting(who);
                }
                wait(left / 1_000_000 + 1);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException();
        } finally {
            if (waiting) {
                waited.remove(number);
            }
            if (inTime) {
                stopWaiting(who);
            }
        }
    }

    /**
     * @return a stream of what is read for the player, which may be used at the same
     *         time as others. It ends with an error if the rest of the item can't be
     *         read, or if the item was closed.
     */
    SeekableInputStream newInputStream() {
        return new SeekableInputStream() {
            private long position;

            @Override
            public void seek(long pos) throws IOException {
                if (pos < 0) {
                    throw new IOException("Negative position");
                }
                position = pos;
            }

            @Override
            public long position() {
                return position;
            }

            @Override
            public long size() throws IOException {
                return getSize();
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                if (len == 0) {
                    return 0;
                }
                byte[] block;
                do {
                    block = get(null, position, 1000);
                } while (block == null);
                int offset = (int) (position % BLOCK);
                int n = Math.min(len, block.length - offset);
                if (n <= 0) {
                    String message = getError();
                    if (message != null) {
                        throw new IOException(message);
                    }
                    return -1;
                }
                System.arraycopy(block, offset, b, off, n);
                position += n;
                return n;
            }

            @Override
            public int read() throws IOException {
                byte[] b = new byte[1];
                return read(b, 0, 1) < 0 ? -1 : b[0] & 0xFF;
            }
        };
    }

    /**
     * @return why the item can't be read, or not up to its end, or null.
     */
    synchronized String getError() {
        return error != null ? error : endError;
    }

    /**
     * @return what is known about the parts of the item given as zeros, or null if
     *         there are none.
     */
    String getUnreadable() {
        return firstError == null || unreadableBytes == 0 ? null
                : getMessage("MediaPlayer.UnreadableParts", unreadableBytes, firstError);
    }

    private static String getMessage(String key, long bytes, String cause) {
        return MessageFormat.format(Messages.getString(key), (bytes + 1023) / 1024, cause);
    }

    /**
     * @return the time that the player waited for the item, in milliseconds.
     */
    synchronized long getWaitedTime() {
        return (waitedTime + (waiter == null ? 0 : System.nanoTime() - waitingSince)) / 1_000_000;
    }

    /**
     * Stops reading. The stream is closed by the thread that reads, after what it
     * is reading now.
     */
    synchronized void close() {
        closed = true;
        blocks.clear();
        notifyAll();
    }

    private void checkOpen() throws IOException {
        if (closed || ended) {
            throw new IOException("Not read anymore");
        }
    }

    private void check() throws IOException {
        checkOpen();
        if (error != null) {
            if (clock.getAsLong() - errorTime < retryTime * 1_000_000) {
                throw new IOException(error);
            }
            error = null;
            notifyAll();
        }
    }

    private void startWaiting(Object who) {
        if (waiter != who) {
            stopWaiting(waiter);
            waiter = who;
            waitingSince = System.nanoTime();
        }
    }

    private void stopWaiting(Object who) {
        if (who != null && waiter == who) {
            waitedTime += System.nanoTime() - waitingSince;
            waiter = null;
        }
    }

    // What the thread that reads does

    /**
     * What is waited for first, the last one asked before the others, and then what
     * comes after each place, what is nearest to the player first.
     */
    private Work chooseWork() {
        if (size < 0) {
            return new Work(0, 0, null);
        }
        // Also what is waited for needs it done: it marks as used what was read ahead
        Work ahead = chooseAhead();
        for (int i = waited.size() - 1; i >= 0; i--) {
            long number = waited.get(i);
            if (isMissing(number)) {
                for (Place place : places) {
                    if (number == place.position / BLOCK) {
                        return newWork(number, place, place.position + place.ahead);
                    }
                }
                return newWork(number, null, 0);
            }
        }
        return ahead;
    }

    /**
     * What to read ahead, if nothing is waited for. What was already read ahead is
     * marked as used, so that it is not dropped before the player comes to it.
     */
    private Work chooseAhead() {
        Work best = null;
        long bestDistance = Long.MAX_VALUE;
        // Shared by the places. The rest is for what was read last
        long left = (long) maxBlocks * BLOCK / 2;
        int count = 0;
        for (Place place : places) {
            count += isRead(place) ? 1 : 0;
        }
        for (Place place : places) {
            if (!isRead(place)) {
                continue;
            }
            long number = place.position / BLOCK;
            long to = Math.min(end, Math.min(place.position + place.ahead, number * BLOCK + left / count));
            left -= Math.max(0, to - number * BLOCK);
            count--;
            boolean found = false;
            for (; number * BLOCK < to; number++) {
                // Marks it as used, if it is there
                if (blocks.get(number) == null && !found) {
                    found = true;
                    long distance = number * BLOCK - place.position;
                    if (distance < bestDistance) {
                        bestDistance = distance;
                        best = newWork(number, place, to);
                    }
                }
            }
        }
        return best;
    }

    /**
     * @return if the player was at a place, or near it, not long ago. Where reads
     *         fail, which may take seconds, just while it is there.
     */
    private boolean isRead(Place place) {
        return visits - place.visit <= STALE && (!place.failed || places.get(0) == place);
    }

    private boolean isMissing(long number) {
        return number * BLOCK < end && !blocks.containsKey(number);
    }

    /**
     * @param to
     *            up to where it is worth to read.
     */
    private Work newWork(long number, Place place, long to) {
        long from = number * BLOCK;
        int most = place == null || isSuspect(from) ? BLOCK : Math.min(place.unit, readSize);
        if (from < suspectStart) {
            to = Math.min(to, suspectStart);
        }
        int count = 1;
        while (count * BLOCK < most && from + count * BLOCK < to && isMissing(number + count)) {
            count++;
        }
        return new Work(from, (int) Math.min(count * BLOCK, end - from), place);
    }

    private boolean isSuspect(long position) {
        return position >= suspectStart && position < suspectEnd;
    }

    /**
     * @return if a part being read is not needed anymore, as the player left its
     *         place, or something else is needed first.
     */
    private synchronized boolean isSuperseded(long from, long to) {
        if (closed) {
            return true;
        }
        for (int i = waited.size() - 1; i >= 0; i--) {
            long number = waited.get(i);
            if (isMissing(number)) {
                return number * BLOCK < from / BLOCK * BLOCK || number * BLOCK >= to;
            }
        }
        return !places.contains(worker.work.place());
    }

    /**
     * What comes after a position can't be given.
     *
     * @param message
     *            why, or null if the item just ends there.
     */
    private synchronized void setEnd(long position, String message) {
        if (position >= end || message != null && forget) {
            return;
        }
        end = position;
        endError = message;
        blocks.keySet().removeIf(number -> number * BLOCK >= position);
        byte[] last = blocks.get(position / BLOCK);
        if (last != null) {
            blocks.put(position / BLOCK, Arrays.copyOf(last, (int) (position % BLOCK)));
        }
        notifyAll();
    }

    private synchronized long getLimit() {
        return end;
    }

    private synchronized void keep(long position, byte[] data, int offset, int length) {
        length = (int) Math.min(length, end - position);
        if (closed || length <= 0) {
            return;
        }
        Long number = position / BLOCK;
        blocks.put(number, Arrays.copyOfRange(data, offset, offset + length));
        damaged.remove(number);
        while (blocks.size() > maxBlocks) {
            Long first = blocks.keySet().iterator().next();
            blocks.remove(first);
            damaged.remove(first);
        }
        notifyAll();
    }

    /**
     * Keeps a block that has zeros for what can't be read.
     *
     * @param failed
     *            if some of it was tried now.
     */
    private synchronized void keepDamaged(long position, byte[] data, int length, boolean failed) {
        if (forget) {
            // All is to be tried again, also this
            return;
        }
        keep(position, data, 0, length);
        if (blocks.containsKey(position / BLOCK)) {
            damaged.add(position / BLOCK);
        }
        if (failed || damagedAt == 0) {
            damagedAt = clock.getAsLong();
        }
    }

    /**
     * The thread that reads, with its stream.
     */
    private final class Worker implements Runnable {
        private SeekableInputStream in;
        private byte[] buffer;
        private Work work;
        // Bytes of the current read already given, or that were read before it failed
        private int loaded;
        private int partlyRead;
        // Reads that failed without any other between them
        private int failedReads;
        private int outOfMemory;

        // Guarded by the reader
        private boolean busy;

        void start() {
            // Never interrupted: that could close a channel of the evidence used by others
            Thread thread = new Thread(this, "MediaReader");
            thread.setDaemon(true);
            thread.start();
        }

        @Override
        public void run() {
            try {
                boolean go = true;
                while (go) {
                    try {
                        go = readNext();
                        outOfMemory = 0;
                    } catch (OutOfMemoryError e) {
                        onOutOfMemory(e);
                    } catch (Throwable e) {
                        // Also the errors: else nothing would be told
                        fail(e);
                    }
                }
            } finally {
                closeStream();
                synchronized (MediaReader.this) {
                    ended = true;
                    MediaReader.this.notifyAll();
                }
            }
        }

        /**
         * @return false if there is nothing more to do.
         */
        private boolean readNext() throws IOException, InterruptedException {
            work = waitForWork();
            if (work == null) {
                return false;
            }
            if (in == null) {
                open();
            }
            if (work.length() > 0) {
                load();
            }
            return true;
        }

        private Work waitForWork() throws InterruptedException {
            synchronized (MediaReader.this) {
                busy = false;
                while (!closed) {
                    if (forget) {
                        forget = false;
                        unreadable.clear();
                        checkedRun = -1;
                    }
                    Work next = error != null ? null : chooseWork();
                    if (next != null) {
                        busy = true;
                        return next;
                    }
                    MediaReader.this.wait();
                }
                return null;
            }
        }

        private void open() throws IOException {
            in = source.getDirectInputStream();
            long length = in.size();
            synchronized (MediaReader.this) {
                if (size < 0) {
                    if (length <= 0) {
                        // With a cause, so just its text is told
                        throw new IOException(Messages.getString("MediaPlayer.EmptyFile"), new EOFException());
                    }
                    size = length;
                    end = length;
                    MediaReader.this.notifyAll();
                }
            }
        }

        private void closeStream() {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable e) {
                    LOGGER.debug("Error closing {}: {}", name, e.toString());
                }
                in = null;
            }
        }

        private void fail(Throwable e) {
            closeStream();
            synchronized (MediaReader.this) {
                if (closed) {
                    return;
                }
                error = e instanceof IOException && e.getCause() != null && e.getMessage() != null ? e.getMessage()
                        : e.toString();
                errorTime = clock.getAsLong();
                MediaReader.this.notifyAll();
            }
            LOGGER.warn("Error reading {} for the media player", name, e);
        }

        /**
         * Drops what is kept, to try again once.
         */
        private void onOutOfMemory(OutOfMemoryError e) {
            closeStream();
            synchronized (MediaReader.this) {
                blocks.clear();
                damaged.clear();
            }
            buffer = null;
            if (++outOfMemory > 1) {
                outOfMemory = 0;
                fail(e);
            }
        }

        /**
         * Reads a part of the item, or some of it, if something else is needed first.
         */
        private void load() throws IOException {
            if (buffer == null) {
                buffer = new byte[MAX_READ];
            }
            long position = work.position();
            int length = work.length();
            boolean suspect = isSuspect(position);
            // The next block with something that can't be read
            long damage = unreadable.getNext(position) / BLOCK * BLOCK;
            if (damage > position) {
                length = (int) Math.min(length, damage - position);
                loaded = 0;
                long begin = clock.getAsLong();
                try {
                    if (!reach(position, position + length)) {
                        return;
                    }
                    readBlocks(position, length);
                    failedReads = 0;
                    wasRead(position, loaded);
                    if (work.place() != null) {
                        synchronized (MediaReader.this) {
                            work.place().unit = Math.min(MAX_READ, work.place().unit * 2);
                            work.place().failed = false;
                        }
                    }
                    return;
                } catch (OutOfMemoryError e) {
                    throw e;
                } catch (IOException | RuntimeException | Error e) {
                    unreadable.lost(clock.getAsLong() - begin);
                    if (suspect && unreadable.isSlow()) {
                        // It already failed with others: not a third time
                        unreadable.failed(position, length, 0);
                    }
                    onReadError(position + loaded, e);
                }
                if (length > BLOCK) {
                    // Block by block, to find what can't be read
                    suspectStart = position + loaded;
                    suspectEnd = position + length;
                    return;
                }
            }
            loadParts(position, Math.min(BLOCK, length));
        }

        /**
         * Gets to a position to read from it. If all that comes before it must be read
         * too, as in compressed files, the last of it is kept: a search goes back from
         * there to the key frame before it, and all would be read again.
         *
         * @param to
         *            where what is needed ends.
         * @return false if something else is needed first.
         */
        private boolean reach(long position, long to) throws IOException {
            // Whole blocks
            long before = Math.min(MAX_BEFORE, (long) (maxBlocks / 2) * BLOCK);
            long from = position;
            for (long left = in.approach(from); left > 0; left = in.approach(from)) {
                if (isSuperseded(position, to)) {
                    return false;
                }
                long next = (from - left + BLOCK - 1) / BLOCK * BLOCK;
                from = Math.min(position, Math.max(next, position - before));
            }
            while (from < position) {
                int length = (int) Math.min(READ_BEFORE, position - from);
                if (readFully(from, buffer, 0, length) < length) {
                    // It ends before the position, which will be seen there
                    return true;
                }
                wasRead(from, length);
                for (int i = 0; i < length; i += BLOCK) {
                    keep(from + i, buffer, i, BLOCK);
                }
                if (isSuperseded(position, to)) {
                    return false;
                }
                from += length;
            }
            return true;
        }

        private void seek(long position) throws IOException {
            if (in.position() != position) {
                in.seek(position);
            }
        }

        /**
         * Reads some blocks, giving each one as soon as it is read.
         */
        private void readBlocks(long position, int length) throws IOException {
            long begin = clock.getAsLong();
            seek(position);
            int filled = 0;
            int empty = 0;
            while (filled < length) {
                int n = in.read(buffer, filled, length - filled);
                if (n < 0) {
                    keep(position + loaded, buffer, loaded, filled - loaded);
                    loaded = filled;
                    setEnd(position + filled, null);
                    return;
                }
                if (n == 0) {
                    if (++empty >= MAX_EMPTY_READS) {
                        throw new IOException("Nothing was read at " + (position + filled));
                    }
                    continue;
                }
                empty = 0;
                filled += n;
                while (loaded < filled && (filled - loaded >= BLOCK || filled == length)) {
                    int m = Math.min(BLOCK, filled - loaded);
                    keep(position + loaded, buffer, loaded, m);
                    loaded += m;
                }
                if (loaded == filled && filled < length && isSuperseded(position + filled, position + length)) {
                    return;
                }
            }
            long nanos = clock.getAsLong() - begin;
            if (nanos > SLOW_READ) {
                readSize = Math.max(BLOCK, Integer.highestOneBit(length) / 2);
            } else if (nanos < FAST_READ && length >= readSize) {
                readSize = Math.min(MAX_READ, readSize * 2);
            }
        }

        /**
         * Reads a block part by part, giving zeros for those that can't be read.
         */
        private void loadParts(long position, int length) throws IOException {
            boolean zeros = false;
            boolean failed = false;
            int done = 0;
            while (done < length) {
                long at = position + done;
                if (isSuperseded(position, position + length) || at >= getLimit()) {
                    break;
                }
                long until = unreadable.getEnd(at);
                if (until <= at) {
                    int n = unreadable.isSlow() ? length - done : Math.min(UnreadableParts.UNIT, length - done);
                    n = (int) Math.min(n, unreadable.getNext(at) - at);
                    long begin = clock.getAsLong();
                    partlyRead = 0;
                    try {
                        int read = readFully(at, buffer, done, n);
                        failedReads = 0;
                        wasRead(at, read);
                        done += read;
                        if (read < n) {
                            length = done;
                            setEnd(at + read, null);
                        }
                        continue;
                    } catch (OutOfMemoryError e) {
                        throw e;
                    } catch (IOException | RuntimeException | Error e) {
                        // Some streams give what comes before
                        wasRead(at, partlyRead);
                        at += partlyRead;
                        done += partlyRead;
                        until = unreadable.failed(at, n - partlyRead, clock.getAsLong() - begin);
                        failed = true;
                        onReadError(at, e);
                        checkRest(e);
                    }
                }
                int n = (int) Math.min(until - at, length - done);
                Arrays.fill(buffer, done, done + n, (byte) 0);
                zeros = true;
                done += n;
            }
            if (done < length && position + done < getLimit()) {
                // Something else is needed first
                return;
            }
            if (zeros) {
                keepDamaged(position, buffer, done, failed);
            } else {
                keep(position, buffer, 0, done);
            }
        }

        private void wasRead(long position, int length) {
            unreadable.read(position, length);
            if (unreadableBytes > 0) {
                // It may be a part that could not be read before
                unreadableBytes = unreadable.getTotal(size);
            }
        }

        /**
         * @return the number of bytes read, less than asked only at the end of the item.
         */
        private int readFully(long position, byte[] b, int offset, int length) throws IOException {
            seek(position);
            int total = 0;
            int empty = 0;
            while (total < length) {
                int n = in.read(b, offset + total, length - total);
                if (n < 0) {
                    break;
                }
                if (n > 0) {
                    empty = 0;
                } else if (++empty >= MAX_EMPTY_READS) {
                    throw new IOException("Nothing was read at " + (position + total));
                }
                total += n;
                partlyRead = total;
            }
            return total;
        }

        /**
         * Opens the stream again after an error, but not after each one in a row: a
         * compressed file would be read again from its start every time.
         */
        private void onReadError(long position, Throwable e) throws IOException {
            if (firstError == null) {
                firstError = e.toString();
            }
            unreadableBytes = unreadable.getTotal(size);
            if (work.place() != null) {
                synchronized (MediaReader.this) {
                    work.place().failed = true;
                }
            }
            if (failedReads++ == 0) {
                LOGGER.info("Error reading {} at {} for the media player, trying again: {}", name, position,
                        e.toString());
                closeStream();
                try {
                    in = source.getDirectInputStream();
                } catch (IOException | RuntimeException e1) {
                    throw new IOException("The file can't be read anymore: " + e1, e1);
                }
            }
        }

        /**
         * After many failures in a row, sees if the end of the item can be read. If it
         * can't, as in a damaged compressed file or in a copy that is not complete,
         * nothing else is expected to be read.
         */
        private void checkRest(Throwable e) {
            long start = unreadable.getRunStart();
            long length = unreadable.getRunEnd() - start;
            boolean toEnd = unreadable.getRunEnd() >= size;
            if (start == checkedRun || !(toEnd ? length >= Math.min(REST_LENGTH, size / 10)
                    : length >= REST_LENGTH && unreadable.getFailures() >= REST_FAILURES)) {
                return;
            }
            checkedRun = start;
            int n = (int) Math.min(UnreadableParts.UNIT, size);
            try {
                readFully(size - n, new byte[n], 0, n);
            } catch (IOException | RuntimeException | Error e1) {
                LOGGER.warn("{} can't be read from {} on: {}", name, start, e.toString());
                setEnd(start, getMessage("MediaPlayer.UnreadableRest", start, e.toString()));
            }
        }
    }

    /**
     * @return if there is nothing to be read now, for tests.
     */
    synchronized boolean isIdle() {
        return !worker.busy && chooseWork() == null;
    }

    /**
     * @return the number of bytes kept, for tests.
     */
    synchronized long getKept() {
        long total = 0;
        for (Map.Entry<Long, byte[]> block : blocks.entrySet()) {
            total += block.getValue().length;
        }
        return total;
    }
}
