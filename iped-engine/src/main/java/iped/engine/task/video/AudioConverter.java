package iped.engine.task.video;

import java.io.File;
import java.io.IOException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.engine.io.TimeoutException;
import iped.io.SeekableInputStream;

/**
 * Converts audio to the WAV files that speech recognizers take, with the FFmpeg
 * libraries in helper processes (see {@link FFmpegHelper}): one channel, with 16
 * bits samples at 16 kHz.
 */
public final class AudioConverter {

    private static final Logger logger = LoggerFactory.getLogger(AudioConverter.class);

    private static final int SAMPLE_RATE = 16000;

    /**
     * How long to wait for a helper in use before starting another one, in
     * milliseconds: most conversions take some tens, starting it more than this.
     */
    private static final int PATIENCE = 1000;

    /**
     * Starts a helper process, if none is running, to check that they work.
     *
     * @return the version of the FFmpeg libraries.
     */
    public static String checkAvailable() throws IOException {
        return FFmpegHelper.checkAvailable();
    }

    /**
     * Ends the helper processes, which also make the video thumbs. What other threads
     * are doing with them fails. Others are started if they are needed again, but not
     * by a thread that was interrupted.
     */
    public static void shutdown() {
        FFmpegHelper.shutdown();
    }

    /**
     * Converts the audio of a file.
     *
     * @param wav
     *            to be written. If the conversion fails its content is undefined.
     * @param timeout
     *            in milliseconds.
     * @return false if it could not be converted, e.g. it has no audio, or it can't
     *         be decoded.
     * @throws TimeoutException
     *             if it takes longer.
     * @throws IOException
     *             if a part of the audio could not be read: what was converted is not
     *             all.
     */
    public boolean toWav(File audio, File wav, long timeout) throws IOException {
        return toWav(audio, null, audio.getName(), wav, timeout);
    }

    /**
     * Converts audio that is not a file, which the helper process reads through this
     * one: no temporary copy of it is made.
     *
     * @param name
     *            of the audio, which helps detecting its format.
     * @see #toWav(File, File, long)
     */
    public boolean toWav(SeekableInputStream audio, String name, File wav, long timeout) throws IOException {
        return toWav(null, VideoThumbsMaker.getReader(audio, audio.size()), name, wav, timeout);
    }

    private boolean toWav(File file, FFmpegLibs.Reader reader, String name, File wav, long timeout)
            throws IOException {
        FFmpegHelper helper = FFmpegHelper.acquire(PATIENCE);
        boolean reusable = false;
        try {
            FFmpegAudio.Result result = helper.convertAudio(file, reader, name, wav, SAMPLE_RATE,
                    (int) Math.min(Integer.MAX_VALUE, timeout));
            reusable = true;
            logger.debug("Audio of {} converted: {}", name, result);
            if (result.timeout) {
                throw new TimeoutException("Timeout converting audio");
            }
            IOException readError = helper.getReadError();
            if (readError != null) {
                throw new IOException("The audio could not be read: " + readError, readError);
            }
            return result.error == null && result.length > 0;

        } catch (FFmpegHelper.HelperTimeoutException e) {
            logger.warn("{} ({})", e.getMessage(), name);
            throw new TimeoutException(e.getMessage());

        } catch (FFmpegHelper.HelperCrashException e) {
            logger.warn("{} while converting the audio of {}", e.getMessage(), name);
            return false;

        } finally {
            FFmpegHelper.release(helper, reusable);
        }
    }
}
