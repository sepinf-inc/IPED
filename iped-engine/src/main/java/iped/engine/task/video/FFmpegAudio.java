package iped.engine.task.video;

import static iped.engine.task.video.FFmpegApi.av_channel_layout_describe;
import static iped.engine.task.video.FFmpegApi.av_dict_free;
import static iped.engine.task.video.FFmpegApi.av_dict_set;
import static iped.engine.task.video.FFmpegApi.av_find_best_stream;
import static iped.engine.task.video.FFmpegApi.av_frame_alloc;
import static iped.engine.task.video.FFmpegApi.av_frame_free;
import static iped.engine.task.video.FFmpegApi.av_frame_unref;
import static iped.engine.task.video.FFmpegApi.av_get_sample_fmt_name;
import static iped.engine.task.video.FFmpegApi.av_packet_alloc;
import static iped.engine.task.video.FFmpegApi.av_packet_free;
import static iped.engine.task.video.FFmpegApi.av_packet_unref;
import static iped.engine.task.video.FFmpegApi.av_read_frame;
import static iped.engine.task.video.FFmpegApi.avcodec_alloc_context3;
import static iped.engine.task.video.FFmpegApi.avcodec_descriptor_get;
import static iped.engine.task.video.FFmpegApi.avcodec_find_decoder;
import static iped.engine.task.video.FFmpegApi.avcodec_free_context;
import static iped.engine.task.video.FFmpegApi.avcodec_open2;
import static iped.engine.task.video.FFmpegApi.avcodec_parameters_to_context;
import static iped.engine.task.video.FFmpegApi.avcodec_receive_frame;
import static iped.engine.task.video.FFmpegApi.avcodec_send_packet;
import static iped.engine.task.video.FFmpegApi.avformat_find_stream_info;
import static iped.engine.task.video.FFmpegHeaders.AVDISCARD_ALL;
import static iped.engine.task.video.FFmpegHeaders.AVERROR_EAGAIN;
import static iped.engine.task.video.FFmpegHeaders.AVERROR_EOF;
import static iped.engine.task.video.FFmpegHeaders.AVERROR_EXIT;
import static iped.engine.task.video.FFmpegHeaders.AVMEDIA_TYPE_AUDIO;
import static iped.engine.task.video.FFmpegHeaders.AV_CHANNEL_ORDER_UNSPEC;
import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;

import java.io.Closeable;
import java.io.DataInput;
import java.io.DataOutput;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import iped.engine.task.video.FFmpegApi.AVChannelLayout;
import iped.engine.task.video.FFmpegApi.AVCodec;
import iped.engine.task.video.FFmpegApi.AVCodecContext;
import iped.engine.task.video.FFmpegApi.AVCodecDescriptor;
import iped.engine.task.video.FFmpegApi.AVDictionary;
import iped.engine.task.video.FFmpegApi.AVFormatContext;
import iped.engine.task.video.FFmpegApi.AVFrame;
import iped.engine.task.video.FFmpegApi.AVPacket;
import iped.engine.task.video.FFmpegApi.AVStream;

/**
 * Converts the audio of a file to a WAV file with the FFmpeg libraries, as
 * speech recognizers take it: one channel, with samples of 16 bits.
 */
final class FFmpegAudio implements Closeable {

    /**
     * Errors in a row reading packets after which a file is taken as ended: after
     * one, some formats go on with the next packet.
     */
    private static final int MAX_READ_ERRORS = 100;

    /**
     * Least energy of the mix of two channels, as a part of that of the louder one:
     * with less they cancel each other, e.g. those of two microphones, one of them
     * wired the other way round. If just one has sound, it is a quarter.
     */
    private static final double MIN_MIX = 0.04;

    /**
     * Energy of the mix of many channels, as a part of what it has if they have
     * nothing in common, below which they cancel each other, and above which they do
     * not anymore.
     */
    private static final double MIN_MANY = 4 * MIN_MIX;
    private static final double ENOUGH_MANY = 0.5;

    /**
     * Two channels are mixed in pieces of a second divided by this, each one as its
     * content needs: a noise in another part of the recording does not matter.
     */
    private static final int PIECES_PER_SECOND = 10;

    /**
     * Samples in which the second channel is turned around, so that it makes no
     * click.
     */
    private static final int TURN = 80;

    /**
     * Other data may come before the header of a WAV file: how much of a file of no
     * known format is searched for it.
     */
    private static final int MAX_WAV_START = 1 << 15;
    private static final Pattern WAV_HEADER = Pattern.compile("RIFF.{4}WAVE", Pattern.DOTALL);

    /**
     * The decoder of iLBC starts with a loud noise of up to 60 ms, which costs the
     * first word: it gets the first packet some times before, and what it gives for
     * them is not used. It is fixed in FFmpeg since November 2026, not in 9.1.
     */
    private static final String ILBC = "ilbc";
    private static final int ILBC_WARM_UP = 4;

    /**
     * Damaged packets are not discarded: what can be decoded of them is used.
     */
    private static final Map<String, String> OPTIONS = Map.of(
            // To find all the streams of MPEG transport streams
            "scan_all_pmts", "1");

    private final long deadline;
    private final int sampleRate;
    private AVFormatContext input;
    private AVCodecContext decoder;
    private AVPacket packet;
    private AVFrame frame;
    private AVFrame filtered;
    private WavWriter wav;
    // How many times the first packet is still decoded without using it
    private int warmUp;
    private float[] samples = new float[0];
    // Samples of the channels to be mixed, how many there are, and of how many
    // channels
    private float[] piece = new float[0];
    private int pieceLength;
    private int pieceChannels;
    // If the second channel is subtracted instead of added
    private boolean opposite;
    // The one of many channels used instead of their mix, or -1
    private int single = -1;

    // Converts the frames of this format, or null if they can't be converted
    private PlayerFilterGraph graph;
    private int rate;
    private int format;
    private String layout;

    /**
     * What a conversion gave.
     */
    static final class Result {

        /**
         * Bytes of the samples written, 0 if there is no audio that can be decoded.
         */
        long length;

        /**
         * If the time given ended before the audio.
         */
        boolean timeout;

        /**
         * Why it failed, or null.
         */
        String error;

        void write(DataOutput out) throws IOException {
            out.writeLong(length);
            out.writeBoolean(timeout);
            FFmpegServer.writeString(out, error);
        }

        static Result read(DataInput in) throws IOException {
            Result result = new Result();
            result.length = in.readLong();
            result.timeout = in.readBoolean();
            result.error = FFmpegServer.readString(in);
            return result;
        }

        @Override
        public String toString() {
            return length + " bytes" + (timeout ? ", timeout" : "") + (error != null ? ", " + error : "");
        }
    }

    /**
     * Writes a WAV file of one channel, with samples of 16 bits.
     */
    private static final class WavWriter implements Closeable {

        private static final int HEADER_SIZE = 44;
        private static final int SAMPLE_SIZE = 2;

        /**
         * Most bytes of samples, whose number has 32 bits in the file: 37 hours at 16
         * kHz.
         */
        private static final long MAX_LENGTH = 0xfffff000L;

        private final RandomAccessFile out;
        private final int sampleRate;
        private final byte[] buffer = new byte[1 << 16];
        private int buffered;
        private long length;

        WavWriter(File file, int sampleRate) throws IOException {
            this.sampleRate = sampleRate;
            out = new RandomAccessFile(file, "rw");
            out.setLength(0);
            // The header has the length: it is written at the end
            buffered = HEADER_SIZE;
        }

        boolean isFull() {
            return length >= MAX_LENGTH;
        }

        /**
         * @param samples
         *            from -1 to 1.
         */
        void write(float[] samples, int count) throws IOException {
            for (int i = 0; i < count && !isFull(); i++) {
                int sample = Math.clamp(Math.round(samples[i] * -Short.MIN_VALUE), Short.MIN_VALUE, Short.MAX_VALUE);
                buffer[buffered++] = (byte) sample;
                buffer[buffered++] = (byte) (sample >> 8);
                length += SAMPLE_SIZE;
                if (buffered == buffer.length) {
                    flush();
                }
            }
        }

        private void flush() throws IOException {
            out.write(buffer, 0, buffered);
            buffered = 0;
        }

        void finish() throws IOException {
            flush();
            ByteBuffer header = ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN);
            header.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt((int) (HEADER_SIZE - 8 + length));
            header.put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16);
            // PCM of one channel
            header.putShort((short) 1).putShort((short) 1).putInt(sampleRate).putInt(sampleRate * SAMPLE_SIZE);
            header.putShort((short) SAMPLE_SIZE).putShort((short) (8 * SAMPLE_SIZE));
            header.put("data".getBytes(StandardCharsets.US_ASCII)).putInt((int) length);
            out.seek(0);
            out.write(header.array());
        }

        @Override
        public void close() throws IOException {
            out.close();
        }
    }

    private FFmpegAudio(int sampleRate, long deadline) {
        this.sampleRate = sampleRate;
        this.deadline = deadline;
    }

    /**
     * Converts the audio of a file: the track that would be played, if it has many,
     * with all its channels mixed.
     *
     * @param name
     *            of the file, which helps detecting its format.
     * @param output
     *            the WAV file, which is complete only if something was decoded before
     *            the timeout.
     * @param timeout
     *            in milliseconds.
     */
    static Result convert(FFmpegLibs.Reader reader, String name, File output, int sampleRate, int timeout)
            throws IOException {
        try (FFmpegAudio audio = new FFmpegAudio(sampleRate, FFmpegLibs.deadline(timeout))) {
            return audio.convert(reader, name, output);
        }
    }

    /**
     * @return the position of the first header of a WAV file, or -1.
     */
    private static int findWav(FFmpegLibs.Reader reader) throws IOException {
        StringBuilder start = new StringBuilder();
        byte[] buffer = new byte[MAX_WAV_START];
        int n;
        while (start.length() < MAX_WAV_START && (n = reader.read(start.length(), buffer, buffer.length)) > 0) {
            start.append(new String(buffer, 0, n, StandardCharsets.ISO_8859_1));
        }
        Matcher header = WAV_HEADER.matcher(start);
        return header.find() ? header.start() : -1;
    }

    /**
     * @return a reader of what the file has from a position on.
     */
    private static FFmpegLibs.Reader from(FFmpegLibs.Reader reader, int start) {
        return new FFmpegLibs.Reader() {

            @Override
            public long size() {
                return reader.size() - start;
            }

            @Override
            public int read(long position, byte[] buffer, int length) throws IOException {
                return reader.read(start + position, buffer, length);
            }
        };
    }

    private Result convert(FFmpegLibs.Reader reader, String name, File output) throws IOException {
        Result result = new Result();
        input = FFmpegLibs.openInput(reader, name, null, OPTIONS, deadline);
        if (input == null && !FFmpegLibs.mustStop(deadline)) {
            int start = findWav(reader);
            if (start > 0) {
                input = FFmpegLibs.openInput(from(reader, start), name, null, OPTIONS, deadline);
            }
        }
        int index = input == null ? -1 : openStream();
        if (index < 0) {
            result.timeout = FFmpegLibs.mustStop(deadline);
            result.error = "No audio that can be decoded";
            return result;
        }
        packet = av_packet_alloc();
        frame = av_frame_alloc();
        filtered = av_frame_alloc();
        if (packet == null || frame == null || filtered == null) {
            throw new IOException("Out of memory");
        }
        wav = new WavWriter(output, sampleRate);
        result.timeout = !decode(index);
        wav.finish();
        result.length = wav.length;
        Throwable readError = FFmpegLibs.getReadError();
        if (result.length == 0) {
            result.error = "Nothing could be decoded";
        } else if (readError != null) {
            // What was converted is not all
            result.error = "Error reading it: " + readError;
        }
        return result;
    }

    /**
     * Opens the decoder of the audio.
     *
     * @return its stream, or -1 if there is none.
     */
    private int openStream() throws IOException {
        // What it does not find may be found when decoding
        avformat_find_stream_info(input);
        int index;
        try (Arena arena = Arena.ofConfined()) {
            // Just of those with a decoder
            index = av_find_best_stream(input, AVMEDIA_TYPE_AUDIO, -1, -1, arena.allocate(ADDRESS), 0);
        }
        if (index < 0) {
            return -1;
        }
        for (int i = 0; i < input.nb_streams(); i++) {
            if (i != index) {
                input.streams(i).discard(AVDISCARD_ALL);
            }
        }
        AVStream stream = input.streams(index);
        AVCodec codec = avcodec_find_decoder(stream.codecpar().codec_id());
        decoder = codec == null ? null : avcodec_alloc_context3(codec);
        if (decoder == null) {
            throw new IOException("No decoder");
        }
        AVDictionary options = new AVDictionary();
        try {
            FFmpegLibs.check(avcodec_parameters_to_context(decoder, stream.codecpar()));
            decoder.pkt_timebase(stream.time_base());
            av_dict_set(options, "threads", "1", 0);
            FFmpegLibs.check(avcodec_open2(decoder, codec, options));
        } finally {
            av_dict_free(options);
        }
        AVCodecDescriptor descriptor = avcodec_descriptor_get(stream.codecpar().codec_id());
        warmUp = descriptor != null && ILBC.equals(descriptor.name()) ? ILBC_WARM_UP : 0;
        return index;
    }

    /**
     * @return false if the time ended before.
     */
    private boolean decode(int index) throws IOException {
        // The end of the samples of a MOV or MP4 file may be just that of a damaged
        // position in its index: those after it may be fine. At the end of the file it
        // is told again and again
        boolean goOnAfterEnd = input.iformat().name().startsWith("mov,");
        int errors = 0;
        while (!wav.isFull()) {
            if (FFmpegLibs.mustStop(deadline)) {
                return false;
            }
            int ret = av_read_frame(input, packet);
            if (ret < 0) {
                if (ret == AVERROR_EXIT) {
                    return false;
                }
                if (++errors > MAX_READ_ERRORS || (ret == AVERROR_EOF && !goOnAfterEnd)) {
                    break;
                }
                continue;
            }
            errors = 0;
            try {
                // An empty packet would tell the decoder that the input ended
                if (packet.stream_index() == index && packet.size() > 0) {
                    for (; warmUp > 0; warmUp--) {
                        decode(packet);
                    }
                    decode(packet);
                }
            } finally {
                av_packet_unref(packet);
            }
        }
        decode(null);
        finishGraph();
        return !FFmpegLibs.mustStop(deadline);
    }

    /**
     * @param packet
     *            null at the end, for the frames that the decoder still has.
     */
    private void decode(AVPacket packet) throws IOException {
        // Damaged packets are skipped
        avcodec_send_packet(decoder, packet);
        while (true) {
            int ret = avcodec_receive_frame(decoder, frame);
            if (ret == AVERROR_EAGAIN || ret == AVERROR_EOF || FFmpegLibs.mustStop(deadline)) {
                return;
            }
            if (ret >= 0) {
                try {
                    addFrame();
                } finally {
                    av_frame_unref(frame);
                }
            }
        }
    }

    /**
     * Converts the frame decoded and writes what it gives.
     */
    private void addFrame() throws IOException {
        if (warmUp > 0 || frame.nb_samples() <= 0 || frame.sample_rate() <= 0) {
            return;
        }
        AVChannelLayout channels = frame.ch_layout();
        boolean known = channels.order() != AV_CHANNEL_ORDER_UNSPEC;
        String frameLayout = known ? av_channel_layout_describe(channels) : channels.nb_channels() + "C";
        if (frame.sample_rate() != rate || frame.format() != format || !Objects.equals(layout, frameLayout)) {
            finishGraph();
            rate = frame.sample_rate();
            format = frame.format();
            layout = frameLayout;
            try {
                buildGraph(channels.nb_channels(), known);
            } catch (IOException e) {
                // As that of damaged packets, which may tell anything: just what has this
                // format is skipped
                FFmpegLibs.log("Audio of " + rate + " Hz, " + layout + " not converted", e);
            }
        }
        if (graph != null) {
            graph.add(frame);
            writeFiltered();
        }
    }

    private void buildGraph(int channels, boolean known) throws IOException {
        String formatName = av_get_sample_fmt_name(format);
        if (formatName == null || layout == null) {
            throw new IOException("Unknown audio format");
        }
        if ((known || channels <= 2) && !hasRepeatedNames(layout)) {
            try {
                // The mix of more than two channels is as loud as the loudest can be, as for
                // samples that are integers: it is not clipped
                graph = buildGraph(formatName, known ? layout : channels + "c",
                        "aresample=" + sampleRate + ":rematrix_maxval=1,aformat=sample_fmts=flt:channel_layouts="
                                + (channels == 1 ? "mono" : "stereo"));
                return;
            } catch (IOException e) {
                // FFmpeg does not know how to mix those channels
            }
        }
        // It is not known which channels they are, e.g. those of a recorder with many
        // microphones: they are mixed here, the same of each one. The usual ones when
        // there are that many could include one for bass, which would be left out
        graph = buildGraph(formatName, layout, "aresample=" + sampleRate + ",aformat=sample_fmts=flt");
    }

    /**
     * @return if a layout, as FFmpeg describes it, has the same name for more than
     *         one channel, e.g. 4 channels (FL+FR+FL+FR): it would use just the first
     *         ones.
     */
    static boolean hasRepeatedNames(String layout) {
        int start = layout.indexOf('(');
        int end = layout.lastIndexOf(')');
        if (start < 0 || end < start) {
            return false;
        }
        String[] names = layout.substring(start + 1, end).split("\\+");
        return new HashSet<>(Arrays.asList(names)).size() < names.length;
    }

    private PlayerFilterGraph buildGraph(String formatName, String layout, String filters) throws IOException {
        return new PlayerFilterGraph(false, Map.of("time_base", "1/" + rate, "sample_rate", String.valueOf(rate),
                "sample_fmt", formatName, "channel_layout", layout), filters, 1);
    }

    /**
     * Writes what the filters still have, and closes them.
     */
    private void finishGraph() throws IOException {
        if (graph != null) {
            graph.add(null);
            writeFiltered();
            writePiece();
            graph.close();
            graph = null;
        }
    }

    private void writeFiltered() throws IOException {
        while (graph.get(filtered)) {
            try {
                int count = filtered.nb_samples();
                int channels = filtered.ch_layout().nb_channels();
                MemorySegment data = filtered.data(0);
                if (data != null && count > 0) {
                    int length = Math.multiplyExact(count, channels);
                    if (samples.length < length) {
                        samples = new float[length];
                    }
                    MemorySegment.copy(data.reinterpret((long) length * Float.BYTES), JAVA_FLOAT, 0, samples, 0,
                            length);
                    if (channels > 1) {
                        addToPiece(length, channels);
                    } else {
                        wav.write(samples, count);
                    }
                }
            } finally {
                av_frame_unref(filtered);
            }
        }
    }

    /**
     * Adds the samples of the channels to the piece, and writes it when it is
     * complete.
     */
    private void addToPiece(int length, int channels) throws IOException {
        if (channels != pieceChannels) {
            writePiece();
            pieceChannels = channels;
            piece = new float[sampleRate / PIECES_PER_SECOND * channels];
            opposite = false;
            single = -1;
        }
        int added = 0;
        while (added < length) {
            int n = Math.min(length - added, piece.length - pieceLength);
            System.arraycopy(samples, added, piece, pieceLength, n);
            added += n;
            pieceLength += n;
            if (pieceLength == piece.length) {
                writePiece();
            }
        }
    }

    /**
     * Mixes the channels of the piece and writes it.
     */
    private void writePiece() throws IOException {
        if (pieceLength == 0) {
            return;
        }
        int count = pieceLength / pieceChannels;
        if (pieceChannels == 2) {
            mixTwo(count);
        } else {
            mixMany(count);
        }
        pieceLength = 0;
        wav.write(piece, count);
    }

    /**
     * Mixes the channels of the piece, the same of each one. Where they would cancel
     * each other, e.g. those of a microphone for sound from all around, the loudest
     * one is used instead.
     */
    private void mixMany(int count) {
        int channels = pieceChannels;
        // Sums of the squares of the samples
        double[] energies = new double[channels];
        double mix = 0;
        for (int i = 0; i < count; i++) {
            double sum = 0;
            for (int c = 0; c < channels; c++) {
                float sample = piece[i * channels + c];
                energies[c] += sample * sample;
                sum += sample;
            }
            mix += sum * sum;
        }
        double all = 0;
        int loudest = 0;
        for (int c = 0; c < channels; c++) {
            all += energies[c];
            loudest = energies[c] > energies[loudest] ? c : loudest;
        }
        int before = single;
        if (mix < (before < 0 ? MIN_MANY : ENOUGH_MANY) * all) {
            // The same one, unless another is clearly louder
            single = before < 0 || energies[loudest] > 2 * energies[before] ? loudest : before;
        } else if (all > 0) {
            single = -1;
        }
        for (int i = 0; i < count; i++) {
            float next = getSample(i * channels, channels, single);
            if (i < TURN && before != single) {
                float last = getSample(i * channels, channels, before);
                next = last + (next - last) * i / TURN;
            }
            piece[i] = next;
        }
    }

    /**
     * @param channel
     *            or -1 for the mix of all.
     */
    private float getSample(int start, int channels, int channel) {
        if (channel >= 0) {
            return piece[start + channel];
        }
        float sum = 0;
        for (int c = 0; c < channels; c++) {
            sum += piece[start + c];
        }
        return sum / channels;
    }

    /**
     * Mixes the two channels of the piece. The second one is turned around where they
     * would cancel each other, until they are clearly alike again.
     */
    private void mixTwo(int count) {
        // Sums of the squares of the samples
        double left = 0;
        double right = 0;
        double mix = 0;
        for (int i = 0; i < pieceLength; i += 2) {
            float both = (piece[i] + piece[i + 1]) / 2;
            left += piece[i] * piece[i];
            right += piece[i + 1] * piece[i + 1];
            mix += both * both;
        }
        float before = opposite ? -1 : 1;
        if (mix < MIN_MIX * Math.max(left, right)) {
            opposite = true;
        } else if (3 * mix > left + right) {
            // Louder than their difference: it has the rest of (left + right) / 2, less
            // than half of what the mix has
            opposite = false;
        }
        float after = opposite ? -1 : 1;
        for (int i = 0; i < count; i++) {
            float sign = i < TURN ? before + (after - before) * i / TURN : after;
            piece[i] = (piece[2 * i] + sign * piece[2 * i + 1]) / 2;
        }
    }

    @Override
    public void close() throws IOException {
        if (graph != null) {
            graph.close();
        }
        av_packet_free(packet);
        av_frame_free(frame);
        av_frame_free(filtered);
        avcodec_free_context(decoder);
        if (input != null) {
            FFmpegLibs.closeInput(input);
        }
        if (wav != null) {
            wav.close();
        }
    }
}
