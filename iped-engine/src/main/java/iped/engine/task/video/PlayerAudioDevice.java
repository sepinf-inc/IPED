package iped.engine.task.video;

import java.io.Closeable;
import java.io.IOException;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.SourceDataLine;

/**
 * Where the media player writes the audio to be heard: samples of
 * {@link #RATE}, {@link #CHANNELS}, 16 bits, signed, little-endian.
 */
interface PlayerAudioDevice extends Closeable {

    int RATE = 48000;
    int CHANNELS = 2;

    /**
     * Size, in bytes, of the samples of all the channels at an instant.
     */
    int FRAME_SIZE = 2 * CHANNELS;

    /**
     * System property with the device to use: {@link #SILENT}, for the tests, or
     * the default one of the system.
     */
    String DEVICE_PROPERTY = "iped.player.audio";

    /**
     * A device that plays nothing, at the pace of a real one.
     */
    String SILENT = "silent";

    /**
     * @return how many bytes can be written without waiting.
     */
    int available();

    /**
     * Writes samples. Waits for space if it is started, else writes what fits.
     *
     * @return the number of bytes written.
     */
    int write(byte[] data, int offset, int length);

    void start();

    /**
     * Pauses. The samples written are kept.
     */
    void stop();

    /**
     * Discards the samples written and not played. It must be stopped.
     */
    void flush();

    /**
     * @return the number of samples (of each channel) played since it was opened,
     *         with those discarded.
     */
    long getPosition();

    @Override
    void close();

    /**
     * Opens a device that keeps some milliseconds of audio to play.
     */
    interface Opener {
        PlayerAudioDevice open(int bufferMillis) throws IOException;
    }

    static PlayerAudioDevice open(int bufferMillis) throws IOException {
        int bufferSize = RATE * bufferMillis / 1000 * FRAME_SIZE;
        if (SILENT.equals(System.getProperty(DEVICE_PROPERTY))) {
            return new SilentDevice(bufferSize);
        }
        return new JavaSoundDevice(bufferSize);
    }

    /**
     * The default device of the system, through Java Sound.
     */
    final class JavaSoundDevice implements PlayerAudioDevice {

        private final SourceDataLine line;

        JavaSoundDevice(int bufferSize) throws IOException {
            AudioFormat format = new AudioFormat(RATE, 16, CHANNELS, true, false);
            SourceDataLine opened = null;
            try {
                opened = AudioSystem.getSourceDataLine(format);
                opened.open(format, bufferSize);
            } catch (LineUnavailableException | IllegalArgumentException | SecurityException e) {
                // IllegalArgumentException if there is no device
                if (opened != null) {
                    opened.close();
                }
                throw new IOException("No audio device: " + e.getMessage(), e);
            }
            line = opened;
        }

        @Override
        public int available() {
            return line.available();
        }

        @Override
        public int write(byte[] data, int offset, int length) {
            return line.write(data, offset, length);
        }

        @Override
        public void start() {
            line.start();
        }

        @Override
        public void stop() {
            line.stop();
        }

        @Override
        public void flush() {
            line.flush();
        }

        @Override
        public long getPosition() {
            return line.getLongFramePosition();
        }

        @Override
        public void close() {
            line.close();
        }
    }

    /**
     * Plays nothing, at the pace of a real device.
     */
    class SilentDevice implements PlayerAudioDevice {

        private final int bufferSize;
        private long written;
        private double played;
        private long nanos;
        private boolean running;
        private boolean closed;

        SilentDevice(int bufferSize) {
            this.bufferSize = bufferSize;
        }

        private void update() {
            long now = System.nanoTime();
            if (running) {
                played = Math.min(written, played + (now - nanos) * 1e-9 * RATE);
            }
            nanos = now;
        }

        @Override
        public synchronized int available() {
            update();
            return bufferSize - (int) (written - (long) played) * FRAME_SIZE;
        }

        @Override
        public synchronized int write(byte[] data, int offset, int length) {
            int total = 0;
            while (true) {
                int n = Math.min(length - total, available());
                written += n / FRAME_SIZE;
                total += n;
                if (total >= length || !running || closed) {
                    return total;
                }
                try {
                    wait(5);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return total;
                }
            }
        }

        @Override
        public synchronized void start() {
            update();
            running = true;
        }

        @Override
        public synchronized void stop() {
            update();
            running = false;
            notifyAll();
        }

        @Override
        public synchronized void flush() {
            update();
            played = written;
            notifyAll();
        }

        @Override
        public synchronized long getPosition() {
            update();
            return (long) played;
        }

        @Override
        public synchronized void close() {
            closed = true;
            notifyAll();
        }
    }
}
