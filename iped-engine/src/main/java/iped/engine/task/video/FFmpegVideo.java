package iped.engine.task.video;

import static iped.engine.task.video.FFmpegApi.av_buffersink_get_frame_flags;
import static iped.engine.task.video.FFmpegApi.av_buffersrc_add_frame_flags;
import static iped.engine.task.video.FFmpegApi.av_buffersrc_parameters_alloc;
import static iped.engine.task.video.FFmpegApi.av_buffersrc_parameters_set;
import static iped.engine.task.video.FFmpegApi.av_color_primaries_name;
import static iped.engine.task.video.FFmpegApi.av_color_space_name;
import static iped.engine.task.video.FFmpegApi.av_color_transfer_name;
import static iped.engine.task.video.FFmpegApi.av_dict_free;
import static iped.engine.task.video.FFmpegApi.av_dict_iterate;
import static iped.engine.task.video.FFmpegApi.av_dict_set;
import static iped.engine.task.video.FFmpegApi.av_display_rotation_get;
import static iped.engine.task.video.FFmpegApi.av_find_best_stream;
import static iped.engine.task.video.FFmpegApi.av_frame_alloc;
import static iped.engine.task.video.FFmpegApi.av_frame_apply_cropping;
import static iped.engine.task.video.FFmpegApi.av_frame_free;
import static iped.engine.task.video.FFmpegApi.av_frame_get_side_data;
import static iped.engine.task.video.FFmpegApi.av_frame_move_ref;
import static iped.engine.task.video.FFmpegApi.av_frame_remove_side_data;
import static iped.engine.task.video.FFmpegApi.av_frame_unref;
import static iped.engine.task.video.FFmpegApi.av_free;
import static iped.engine.task.video.FFmpegApi.av_guess_frame_rate;
import static iped.engine.task.video.FFmpegApi.av_index_search_timestamp;
import static iped.engine.task.video.FFmpegApi.av_packet_alloc;
import static iped.engine.task.video.FFmpegApi.av_packet_free;
import static iped.engine.task.video.FFmpegApi.av_packet_side_data_get;
import static iped.engine.task.video.FFmpegApi.av_packet_unref;
import static iped.engine.task.video.FFmpegApi.av_read_frame;
import static iped.engine.task.video.FFmpegApi.av_rescale;
import static iped.engine.task.video.FFmpegApi.avcodec_alloc_context3;
import static iped.engine.task.video.FFmpegApi.avcodec_descriptor_get;
import static iped.engine.task.video.FFmpegApi.avcodec_find_decoder;
import static iped.engine.task.video.FFmpegApi.avcodec_flush_buffers;
import static iped.engine.task.video.FFmpegApi.avcodec_free_context;
import static iped.engine.task.video.FFmpegApi.avcodec_open2;
import static iped.engine.task.video.FFmpegApi.avcodec_parameters_to_context;
import static iped.engine.task.video.FFmpegApi.avcodec_receive_frame;
import static iped.engine.task.video.FFmpegApi.avcodec_send_packet;
import static iped.engine.task.video.FFmpegApi.avfilter_get_by_name;
import static iped.engine.task.video.FFmpegApi.avfilter_graph_alloc;
import static iped.engine.task.video.FFmpegApi.avfilter_graph_alloc_filter;
import static iped.engine.task.video.FFmpegApi.avfilter_graph_config;
import static iped.engine.task.video.FFmpegApi.avfilter_graph_free;
import static iped.engine.task.video.FFmpegApi.avfilter_graph_parse2;
import static iped.engine.task.video.FFmpegApi.avfilter_init_dict;
import static iped.engine.task.video.FFmpegApi.avfilter_inout_free;
import static iped.engine.task.video.FFmpegApi.avfilter_link;
import static iped.engine.task.video.FFmpegApi.avformat_find_stream_info;
import static iped.engine.task.video.FFmpegApi.avformat_index_get_entries_count;
import static iped.engine.task.video.FFmpegApi.avformat_index_get_entry;
import static iped.engine.task.video.FFmpegApi.avformat_seek_file;
import static iped.engine.task.video.FFmpegApi.ints;
import static iped.engine.task.video.FFmpegHeaders.AVCOL_PRI_RESERVED;
import static iped.engine.task.video.FFmpegHeaders.AVCOL_PRI_RESERVED0;
import static iped.engine.task.video.FFmpegHeaders.AVCOL_PRI_UNSPECIFIED;
import static iped.engine.task.video.FFmpegHeaders.AVCOL_RANGE_NB;
import static iped.engine.task.video.FFmpegHeaders.AVCOL_RANGE_UNSPECIFIED;
import static iped.engine.task.video.FFmpegHeaders.AVCOL_SPC_RESERVED;
import static iped.engine.task.video.FFmpegHeaders.AVCOL_SPC_UNSPECIFIED;
import static iped.engine.task.video.FFmpegHeaders.AVCOL_TRC_RESERVED;
import static iped.engine.task.video.FFmpegHeaders.AVCOL_TRC_RESERVED0;
import static iped.engine.task.video.FFmpegHeaders.AVCOL_TRC_UNSPECIFIED;
import static iped.engine.task.video.FFmpegHeaders.AVDISCARD_ALL;
import static iped.engine.task.video.FFmpegHeaders.AVDISCARD_DEFAULT;
import static iped.engine.task.video.FFmpegHeaders.AVDISCARD_NONE;
import static iped.engine.task.video.FFmpegHeaders.AVDISCARD_NONREF;
import static iped.engine.task.video.FFmpegHeaders.AVERROR_EAGAIN;
import static iped.engine.task.video.FFmpegHeaders.AVERROR_EOF;
import static iped.engine.task.video.FFmpegHeaders.AVERROR_EXIT;
import static iped.engine.task.video.FFmpegHeaders.AVFMT_GENERIC_INDEX;
import static iped.engine.task.video.FFmpegHeaders.AVINDEX_KEYFRAME;
import static iped.engine.task.video.FFmpegHeaders.AVMEDIA_TYPE_VIDEO;
import static iped.engine.task.video.FFmpegHeaders.AVSEEK_FLAG_BACKWARD;
import static iped.engine.task.video.FFmpegHeaders.AVSEEK_FLAG_BYTE;
import static iped.engine.task.video.FFmpegHeaders.AV_BUFFERSINK_FLAG_NO_REQUEST;
import static iped.engine.task.video.FFmpegHeaders.AV_BUFFERSRC_FLAG_NO_CHECK_FORMAT;
import static iped.engine.task.video.FFmpegHeaders.AV_BUFFERSRC_FLAG_PUSH;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_AMV;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_DVVIDEO;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_FLV1;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_H263;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_H263P;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_H264;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_JPEG2000;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_MJPEG;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_MJPEGB;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_MPEG1VIDEO;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_MPEG2VIDEO;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_MPEG4;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_MSMPEG4V1;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_MSMPEG4V2;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_MSMPEG4V3;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_RV30;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_RV40;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_SP5X;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_SVQ3;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_THP;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_VC1;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_WMV1;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_WMV2;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_WMV3;
import static iped.engine.task.video.FFmpegHeaders.AV_DISPOSITION_ATTACHED_PIC;
import static iped.engine.task.video.FFmpegHeaders.AV_DISPOSITION_TIMED_THUMBNAILS;
import static iped.engine.task.video.FFmpegHeaders.AV_FRAME_CROP_UNALIGNED;
import static iped.engine.task.video.FFmpegHeaders.AV_FRAME_DATA_DISPLAYMATRIX;
import static iped.engine.task.video.FFmpegHeaders.AV_FRAME_FLAG_KEY;
import static iped.engine.task.video.FFmpegHeaders.AV_NOPTS_VALUE;
import static iped.engine.task.video.FFmpegHeaders.AV_PIX_FMT_BGR24;
import static iped.engine.task.video.FFmpegHeaders.AV_PIX_FMT_NONE;
import static iped.engine.task.video.FFmpegHeaders.AV_PKT_DATA_DISPLAYMATRIX;
import static iped.engine.task.video.FFmpegHeaders.AV_PKT_DATA_FRAME_CROPPING;
import static iped.engine.task.video.FFmpegHeaders.AV_PKT_FLAG_KEY;
import static iped.engine.task.video.FFmpegHeaders.AV_TIME_BASE;
import static java.lang.foreign.ValueLayout.ADDRESS;

import java.awt.Dimension;
import java.io.Closeable;
import java.io.DataInput;
import java.io.DataOutput;
import java.io.File;
import java.io.IOException;
import java.lang.foreign.Arena;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import iped.engine.task.video.FFmpegApi.AVBufferSrcParameters;
import iped.engine.task.video.FFmpegApi.AVCodec;
import iped.engine.task.video.FFmpegApi.AVCodecContext;
import iped.engine.task.video.FFmpegApi.AVCodecDescriptor;
import iped.engine.task.video.FFmpegApi.AVCodecParameters;
import iped.engine.task.video.FFmpegApi.AVDictionary;
import iped.engine.task.video.FFmpegApi.AVDictionaryEntry;
import iped.engine.task.video.FFmpegApi.AVFilterContext;
import iped.engine.task.video.FFmpegApi.AVFilterGraph;
import iped.engine.task.video.FFmpegApi.AVFilterInOut;
import iped.engine.task.video.FFmpegApi.AVFormatContext;
import iped.engine.task.video.FFmpegApi.AVFrame;
import iped.engine.task.video.FFmpegApi.AVFrameSideData;
import iped.engine.task.video.FFmpegApi.AVIndexEntry;
import iped.engine.task.video.FFmpegApi.AVPacket;
import iped.engine.task.video.FFmpegApi.AVPacketSideData;
import iped.engine.task.video.FFmpegApi.AVRational;
import iped.engine.task.video.FFmpegApi.AVStream;
import iped.engine.task.video.FFmpegApi.Plane;

/**
 * A video opened with the FFmpeg libraries, to read its information and to
 * extract the frames of its thumbs. Used in the helper processes, see
 * {@link FFmpegServer}. It must be used and closed by the thread that opened
 * it.
 * <p>
 * The thumbs are the frames shown at the centers of equal slices of the video.
 * The time range of the video is read from its packets, as the one stored in
 * the file may be wrong (truncated or fragmented videos). To decode little, a
 * keyframe inside a slice is taken instead of the frame at its center, and the
 * decoder goes on from the previous thumb instead of seeking back to the same
 * keyframe.
 */
final class FFmpegVideo implements Closeable {

    /**
     * From this size on, only the first and the last packets of a video are read to
     * get its time range: reading all of them would take too long.
     */
    static final long TAIL_SCAN_MIN_LENGTH = 32L << 20;

    /**
     * Packets that come this long before the frame wanted are not decoded unless
     * other frames need them, in seconds.
     */
    private static final double SKIP_NONREF = 1;

    /**
     * Distance up to which the decoder goes on to the next frame wanted instead of
     * seeking, when it is not known where the keyframes are, in seconds. Also the
     * most it seeks before the center of a slice then.
     */
    private static final double MAX_CONTINUE = 2;

    private static final double EPSILON = 1e-6;

    // The time a tail scan seeks to, in seconds, which is after the end of any
    // video
    private static final long AFTER_END = 999999999;

    /**
     * Decoders whose reduced resolution decoding is used when the thumbs are much
     * smaller than the video: they decode a smaller image directly. Only decoders
     * of intra frames, as with the others the errors accumulate.
     */
    private static final Set<Integer> LOWRES_CODECS = Set.of(AV_CODEC_ID_MJPEG, AV_CODEC_ID_MJPEGB, AV_CODEC_ID_SP5X,
            AV_CODEC_ID_AMV, AV_CODEC_ID_THP, AV_CODEC_ID_DVVIDEO, AV_CODEC_ID_JPEG2000);

    /**
     * Decoders that can skip the frames no other frame refers to without breaking
     * the next ones. Not HEVC: a frame of a temporal layer may refer to one that it
     * skips.
     */
    private static final Set<Integer> NONREF_CODECS = Set.of(AV_CODEC_ID_H264, AV_CODEC_ID_MPEG1VIDEO,
            AV_CODEC_ID_MPEG2VIDEO, AV_CODEC_ID_MPEG4, AV_CODEC_ID_H263, AV_CODEC_ID_H263P, AV_CODEC_ID_FLV1,
            AV_CODEC_ID_MSMPEG4V1, AV_CODEC_ID_MSMPEG4V2, AV_CODEC_ID_MSMPEG4V3, AV_CODEC_ID_WMV1, AV_CODEC_ID_WMV2,
            AV_CODEC_ID_VC1, AV_CODEC_ID_WMV3, AV_CODEC_ID_RV30, AV_CODEC_ID_RV40, AV_CODEC_ID_SVQ3);

    /**
     * Formats whose index, read from the file, tells where the keyframes are. That
     * of MPEG transport and program streams is built while seeking, from packets
     * that are not all keyframes.
     */
    private static final Set<String> INDEXED_FORMATS = Set.of("mov", "matroska", "avi", "flv", "asf");

    /**
     * Packets read after seeking, at most, before decoding without waiting for a
     * keyframe.
     */
    private static final int MAX_WAIT_KEY = 600;

    /**
     * Time before the one wanted to which formats without an index seek, in
     * seconds: their seeking lands on any packet near it, maybe after the keyframe
     * wanted.
     */
    private static final double SEEK_MARGIN = 1;

    /**
     * Formats whose time range may be wrong (discontinuities in recordings) and
     * that can be read from any position: then the frames are taken at equal
     * distances in the file.
     */
    private static final Set<String> BYTE_SEEK_FORMATS = Set.of("mpegts", "mpegtsraw", "mpeg");

    /**
     * Lowest average bit rate of a video, in bits per second, below which its time
     * range is taken as wrong, when it is long.
     */
    private static final double MIN_BIT_RATE = 16000;

    private static final Map<String, String> OPTIONS = Map.of(
            // To find all the streams of MPEG transport streams, as FFprobe does
            "scan_all_pmts", "1",
            // Incomplete packets, e.g. at the end of truncated videos, would
            // only give broken frames
            "fflags", "+discardcorrupt");

    /**
     * Options for a last try, when nothing was extracted: nothing is discarded, not
     * even the frames that the edit list of a MOV or MP4 file hides.
     */
    private static final Map<String, String> LAST_TRY_OPTIONS = Map.of( //
            "scan_all_pmts", "1", //
            "ignore_editlist", "1");

    /**
     * Information about a video, sent by the helper process.
     */
    static final class Info {
        long durationMs = -1;
        int width;
        int height;
        // Clockwise, in degrees from 0 to 359
        int rotation;
        float fps = -1;
        long bitRate = -1;
        String format;
        String codec;
        final Map<String, String> tags = new LinkedHashMap<>();

        void write(DataOutput out) throws IOException {
            out.writeLong(durationMs);
            out.writeInt(width);
            out.writeInt(height);
            out.writeInt(rotation);
            out.writeFloat(fps);
            out.writeLong(bitRate);
            FFmpegServer.writeString(out, format);
            FFmpegServer.writeString(out, codec);
            out.writeInt(tags.size());
            for (Map.Entry<String, String> tag : tags.entrySet()) {
                FFmpegServer.writeString(out, tag.getKey());
                FFmpegServer.writeString(out, tag.getValue());
            }
        }

        static Info read(DataInput in) throws IOException {
            Info info = new Info();
            info.durationMs = in.readLong();
            info.width = in.readInt();
            info.height = in.readInt();
            info.rotation = in.readInt();
            info.fps = in.readFloat();
            info.bitRate = in.readLong();
            info.format = FFmpegServer.readString(in);
            info.codec = FFmpegServer.readString(in);
            int numTags = in.readInt();
            for (int i = 0; i < numTags; i++) {
                String key = FFmpegServer.readString(in);
                info.tags.put(key, FFmpegServer.readString(in));
            }
            return info;
        }

        void copyTo(VideoProcessResult result) {
            result.setVideoDuration(durationMs);
            result.setDimension(width > 0 && height > 0 ? new Dimension(width, height) : null);
            result.setRotation(rotation);
            result.setFPS(fps);
            result.setBitRate(bitRate);
            result.setVideoFormat(format);
            result.setVideoCodec(codec);
            result.getClipInfos().putAll(tags);
        }
    }

    /**
     * What the extraction of the frames did.
     */
    static final class ExtractResult {
        boolean timeout;
        // The first error, of the frames that could not be extracted
        String error;
        int errors;
        // How the time range was found
        String range = "";
        double start;
        double duration;
        int frames;
        int decoded;
        int seeks;
        int lowres;
        long rangeMs;
        long extractMs;

        void write(DataOutput out) throws IOException {
            out.writeBoolean(timeout);
            FFmpegServer.writeString(out, error);
            out.writeInt(errors);
            FFmpegServer.writeString(out, range);
            out.writeDouble(start);
            out.writeDouble(duration);
            out.writeInt(frames);
            out.writeInt(decoded);
            out.writeInt(seeks);
            out.writeInt(lowres);
            out.writeLong(rangeMs);
            out.writeLong(extractMs);
        }

        static ExtractResult read(DataInput in) throws IOException {
            ExtractResult result = new ExtractResult();
            result.timeout = in.readBoolean();
            result.error = FFmpegServer.readString(in);
            result.errors = in.readInt();
            result.range = FFmpegServer.readString(in);
            result.start = in.readDouble();
            result.duration = in.readDouble();
            result.frames = in.readInt();
            result.decoded = in.readInt();
            result.seeks = in.readInt();
            result.lowres = in.readInt();
            result.rangeMs = in.readLong();
            result.extractMs = in.readLong();
            return result;
        }

        @Override
        public String toString() {
            return String.format(Locale.ROOT,
                    "range %s %.3f+%.3f s (%d ms), %d frames, %d decoded, %d seeks, lowres %d (%d ms)%s%s", range,
                    start, duration, rangeMs, frames, decoded, seeks, lowres, extractMs, timeout ? ", timeout" : "",
                    error == null ? "" : ", " + errors + " errors, first " + error);
        }
    }

    /**
     * Receives the frames extracted, as packed BGR pixels.
     */
    interface FrameSink {
        void frame(int width, int height, Plane pixels);
    }

    /**
     * Where the keyframes are, in seconds: NaN if there is none.
     */
    private interface Keyframes {
        double before(double time);

        double after(double time);
    }

    // The video is a file, or read through a reader
    private final File file;
    private final FFmpegLibs.Reader reader;
    private final String name;
    private final long length;
    // Native memory used while the video is open
    private final Arena arena = Arena.ofConfined();
    private AVFormatContext input;
    private int streamIndex = -1;
    private AVStream stream;
    private double timeBase;
    private final Info info = new Info();
    private boolean lastTry;

    // Extraction
    private ExtractResult result;
    private long deadline;
    private AVCodecContext decoder;
    private AVPacket packet;
    private AVFrame frame;
    // The last frame decoded before the center of a slice
    private AVFrame candidate;
    private AVFrame filtered;
    private AVRational sampleAspectRatio;
    private AVRational frameRate;
    private int lowres;
    private int outWidth;
    private int outHeight;

    // Filters, and what they were built for: when a frame differs, they are
    // built again
    private AVFilterGraph graph;
    private AVFilterContext source;
    private AVFilterContext sink;
    private int format = AV_PIX_FMT_NONE;
    private int frameWidth;
    private int frameHeight;
    private int colorSpace;
    private int colorRange;
    private int alphaMode;
    private boolean hasMatrix;
    private int[] matrix;

    // Number of frames of a video without a usable time range, from which the
    // frames are taken by their numbers: 0 if it has one
    private long totalFrames;
    // If the frames are taken at equal distances in the file, because its time
    // range is wrong
    private boolean byPosition;
    // Packets sent to the decoder since the start, and the number before which
    // the frames that others do not need are skipped
    private long sentPackets;
    private long skipBeforePacket;

    // Decoding position
    private boolean positioned;
    private boolean endOfInput;
    private boolean endOfFile;
    private boolean endOfDecoder;
    private boolean pending;
    private double lastTime = Double.NEGATIVE_INFINITY;
    private long lastPts = AV_NOPTS_VALUE;
    private long lastDuration;
    private double seekTime;
    private double lastKeyTime = Double.NaN;
    private double gop;
    // Packets are skipped until a keyframe after seeking: decoders would make
    // broken frames from the others
    private boolean waitKey;
    private int skipped;
    private boolean skipNonRef;
    // If the next frame decoded is the first after seeking: it is the keyframe
    // decoding started at, which some decoders do not flag
    private boolean firstAfterSeek;
    // Time of the last frame extracted: a frame is not extracted twice
    private double lastWritten = Double.NEGATIVE_INFINITY;
    // If seeking may land after the time asked
    private boolean imprecise;
    // Position in the file of the keyframe decoding started at after seeking
    private long keyPosition = -1;
    // Time asked to the last seek, which the first frame decoded must not be
    // after, NaN if it is not checked
    private double seekTarget = Double.NaN;
    // If the last seek went after the time asked
    private boolean badSeek;

    private FFmpegVideo(File file, FFmpegLibs.Reader reader, String name, long length) {
        this.file = file;
        this.reader = reader;
        this.name = name;
        this.length = length;
    }

    /**
     * Opens a video and reads its information.
     *
     * @param timeout
     *            in milliseconds.
     * @return null if it could not be opened, e.g. it is not a video.
     */
    static FFmpegVideo open(File file, int timeout) {
        return open(new FFmpegVideo(file, null, file.getName(), file.length()), timeout);
    }

    /**
     * Opens a video read through a reader, without a file, and reads its
     * information.
     *
     * @param name
     *            of the video, which helps detecting its format.
     * @param timeout
     *            in milliseconds.
     * @return null if it could not be opened, e.g. it is not a video.
     */
    static FFmpegVideo open(FFmpegLibs.Reader reader, String name, int timeout) {
        return open(new FFmpegVideo(null, reader, name, reader.size()), timeout);
    }

    private static FFmpegVideo open(FFmpegVideo video, int timeout) {
        long start = System.nanoTime();
        boolean ok = false;
        try {
            long deadline = FFmpegLibs.deadline(timeout);
            if (!video.openInput(deadline) || FFmpegLibs.mustStop(deadline)) {
                return null;
            }
            video.chooseStream();
            video.readInfo();
            ok = true;
            if (FFmpegLibs.isVerbose()) {
                System.err.println("FFmpeg info of " + video.name + ": stream " + video.streamIndex + ", duration "
                        + video.info.durationMs + " ms, " + video.info.width + "x" + video.info.height + ", rotation "
                        + video.info.rotation + ", codec " + video.info.format + " ("
                        + (System.nanoTime() - start) / 1000000 + " ms)");
            }
            return video;

        } finally {
            if (!ok) {
                video.close();
            }
        }
    }

    Info getInfo() {
        return info;
    }

    /**
     * @return what the last extraction did, even if it ended with an exception.
     */
    ExtractResult getExtractResult() {
        return result;
    }

    private boolean openInput(long deadline) {
        Map<String, String> options = lastTry ? LAST_TRY_OPTIONS : OPTIONS;
        input = file != null ? FFmpegLibs.openInput(FFmpegLibs.url(file), null, options, deadline)
                : FFmpegLibs.openInput(reader, name, null, options, deadline);
        if (input == null) {
            return false;
        }
        // What it does not find may be found when decoding
        avformat_find_stream_info(input);
        return true;
    }

    /**
     * Chooses the video stream the thumbs are taken from: the one FFmpeg finds best
     * among those it can decode.
     */
    private void chooseStream() {
        // With a pointer for its decoder, it chooses among those that have one
        int index = av_find_best_stream(input, AVMEDIA_TYPE_VIDEO, -1, -1, arena.allocate(ADDRESS), 0);
        if (index >= 0 && isPicture(input.streams(index))) {
            // A picture, e.g. a cover, only if there is no video
            for (int i = 0; i < input.nb_streams(); i++) {
                AVStream other = input.streams(i);
                if (other.codecpar().codec_type() == AVMEDIA_TYPE_VIDEO && !isPicture(other)
                        && avcodec_find_decoder(other.codecpar().codec_id()) != null) {
                    index = i;
                    break;
                }
            }
        }
        if (index >= 0) {
            setStream(index);
        }
    }

    private static boolean isPicture(AVStream stream) {
        return (stream.disposition() & (AV_DISPOSITION_ATTACHED_PIC | AV_DISPOSITION_TIMED_THUMBNAILS)) != 0;
    }

    private void setStream(int index) {
        streamIndex = index;
        stream = input.streams(index);
        AVRational tb = stream.time_base();
        timeBase = tb.num() / (double) tb.den();
    }

    private void readInfo() {
        // The tags of the file, not those of its streams (often technical ones)
        putTags(input.metadata(), info.tags);
        if (stream == null) {
            return;
        }
        AVCodecParameters parameters = stream.codecpar();
        info.width = parameters.width();
        info.height = parameters.height();
        if (stream.duration() != AV_NOPTS_VALUE) {
            info.durationMs = getMillis(stream.duration(), timeBase);
        } else if (input.duration() != AV_NOPTS_VALUE) {
            info.durationMs = getMillis(input.duration(), 1 / (double) AV_TIME_BASE);
        }
        info.rotation = getRotation(parameters);
        AVRational rate = stream.avg_frame_rate();
        if (rate.num() <= 0 || rate.den() <= 0) {
            rate = stream.r_frame_rate();
        }
        if (rate.num() > 0 && rate.den() > 0) {
            info.fps = (float) rate.num() / (float) rate.den();
        }
        if (parameters.bit_rate() > 0) {
            info.bitRate = parameters.bit_rate();
        }
        AVCodecDescriptor descriptor = avcodec_descriptor_get(parameters.codec_id());
        if (descriptor != null) {
            info.format = descriptor.name();
            info.codec = descriptor.long_name();
        }
    }

    private static long getMillis(long ts, double timeBase) {
        double seconds = seconds(ts, timeBase);
        return Double.isNaN(seconds) || seconds < 0 ? -1 : (long) (1000 * seconds);
    }

    /**
     * @return the clockwise rotation, in degrees from 0 to 359, the stream must be
     *         shown with, 0 if none.
     */
    private static int getRotation(AVCodecParameters parameters) {
        AVPacketSideData matrix = av_packet_side_data_get(parameters.coded_side_data(), parameters.nb_coded_side_data(),
                AV_PKT_DATA_DISPLAYMATRIX);
        if (matrix == null || matrix.size() < 9 * Integer.BYTES) {
            return 0;
        }
        // The angle is counterclockwise
        double angle = av_display_rotation_get(matrix.data());
        if (Double.isNaN(angle)) {
            return 0;
        }
        int rotation = (int) Math.round(-angle) % 360;
        return rotation < 0 ? rotation + 360 : rotation;
    }

    private static void putTags(AVDictionary dictionary, Map<String, String> tags) {
        AVDictionaryEntry entry = null;
        while ((entry = av_dict_iterate(dictionary, entry)) != null) {
            String key = entry.key().trim();
            String value = entry.value().trim();
            if (!key.isEmpty() && !value.isEmpty()) {
                tags.put(key, value);
            }
        }
    }

    /**
     * @param ts
     *            a timestamp or a duration.
     * @param timeBase
     *            its unit, in seconds.
     * @return the time in seconds, rounded to microseconds, or NaN if it is not a
     *         number.
     */
    static double seconds(long ts, double timeBase) {
        double seconds = timeBase * ts;
        if (!Double.isFinite(seconds)) {
            return Double.NaN;
        }
        double rounded = new BigDecimal(seconds).setScale(6, RoundingMode.HALF_EVEN).doubleValue();
        return rounded == 0 && seconds < 0 ? -0.0 : rounded;
    }

    /**
     * Extracts frames, at the centers of numThumbs equal slices of the video.
     *
     * @param width
     *            of the frames, already rotated as the video asks for.
     * @param height
     *            of the frames, already rotated as the video asks for.
     * @param timeout
     *            in milliseconds, for reading the time range of the video and again
     *            for extracting the frames. The frames extracted before it are
     *            kept.
     * @param threads
     *            of the decoder.
     */
    ExtractResult extract(int numThumbs, int width, int height, int timeout, int threads, FrameSink frameSink)
            throws IOException {
        result = new ExtractResult();
        if (stream == null || numThumbs <= 0 || width <= 0 || height <= 0) {
            return result;
        }
        outWidth = width;
        outHeight = height;
        for (int i = 0; i < input.nb_streams(); i++) {
            input.streams(i).discard(i == streamIndex ? AVDISCARD_NONE : AVDISCARD_ALL);
        }

        long begin = System.nanoTime();
        setDeadline(timeout);
        if ((stream.disposition() & AV_DISPOSITION_ATTACHED_PIC) != 0) {
            // A single picture, e.g. a cover in an audio file: it is not read with
            // the packets, nor seeked
            result.range = "picture";
            try {
                openDecoder(threads);
                extractPicture(frameSink);
            } finally {
                result.extractMs = (System.nanoTime() - begin) / 1000000;
                if (FFmpegLibs.isVerbose()) {
                    System.err.println("FFmpeg thumbs of " + name + ": " + result);
                }
            }
            return result;
        }
        PacketScan scan = readTimeRange();
        result.rangeMs = (System.nanoTime() - begin) / 1000000;
        if (!(result.duration > 0) || input == null) {
            return result;
        }

        begin = System.nanoTime();
        setDeadline(timeout);
        try {
            openDecoder(threads);
            if (byPosition) {
                extractByPosition(numThumbs, frameSink);
            } else if (totalFrames > 0) {
                extractByNumber(numThumbs, frameSink);
            } else {
                extractFrames(numThumbs, getKeyframes(scan), frameSink);
            }
            if (result.frames == 0 && !result.timeout && !FFmpegLibs.mustStop(deadline)) {
                extractLastTry(numThumbs, frameSink, threads);
            }
        } finally {
            result.extractMs = (System.nanoTime() - begin) / 1000000;
            if (FFmpegLibs.isVerbose()) {
                System.err.println(
                        "FFmpeg thumbs of " + name + ": " + numThumbs + " at " + width + "x" + height + ", " + result);
            }
        }
        return result;
    }

    /**
     * Sets the deadline of what is done next, which the reading functions also
     * check.
     */
    private void setDeadline(int timeout) {
        deadline = FFmpegLibs.deadline(timeout);
        FFmpegLibs.setDeadline(deadline);
    }

    /**
     * Reads the time range of the video from its packets, which also tells where
     * its keyframes are.
     */
    private PacketScan readTimeRange() {
        PacketScan scan;
        if (length < TAIL_SCAN_MIN_LENGTH) {
            scan = scan(false);
            result.range = "full";
        } else {
            // Only the first and the last packets. That is enough if they agree
            // with the duration stored in the file. If not, all the packets are
            // read in the time left.
            scan = scan(true);
            result.range = "tail";
            // Also all if it is a fragmented MP4: its index has only the fragments
            // read, so seeking would start far before the frames wanted
            if ((!scan.isComplete() || isFragmented(scan)) && !FFmpegLibs.mustStop(deadline)) {
                if (!reopen()) {
                    return scan;
                }
                scan = scan(false);
                result.range = "tail+full";
            }
        }
        double start = scan.getStart();
        double end = scan.isComplete() ? scan.getEnd() : Double.NaN;
        boolean valid = !Double.isNaN(start) && end > start;
        if ((!valid || !isPlausible(end - start, scan)) && canSeekBytes()) {
            byPosition = true;
            result.range += "+positions";
            result.duration = length;
        } else if (valid) {
            result.start = start;
            result.duration = end - start;
        } else if (!scan.isTailOnly() && !scan.isTimeout() && scan.getPackets() > 0) {
            // No timestamps, as in raw streams, or not in order: the frames are
            // taken by their numbers
            totalFrames = scan.getPackets();
            result.range += "+frames";
            result.duration = totalFrames;
        } else if (info.durationMs > 0) {
            result.start = Double.isNaN(start) ? 0 : start;
            result.duration = info.durationMs / 1000.0;
            result.range += "+stored";
        }
        return scan;
    }

    /**
     * @return false if a time range is too long for the size of the file or for the
     *         number of frames: the timestamps are broken.
     */
    private boolean isPlausible(double duration, PacketScan scan) {
        if (duration > 3600 && length * 8 / duration < MIN_BIT_RATE) {
            return false;
        }
        if (!scan.isTailOnly() && info.fps > 0 && scan.getPackets() > 0) {
            // Much longer than its frames at its frame rate
            return duration <= Math.max(3600, 50 * scan.getPackets() / info.fps);
        }
        return true;
    }

    private boolean isFragmented(PacketScan scan) {
        if (!input.iformat().name().startsWith("mov,") || info.fps <= 0) {
            return false;
        }
        double duration = scan.isComplete() ? scan.getEnd() - scan.getStart() : info.durationMs / 1000.0;
        return duration > 0 && avformat_index_get_entries_count(stream) < 0.5 * duration * info.fps;
    }

    private boolean canSeekBytes() {
        String name = input.iformat().name();
        for (String format : name.split(",")) {
            if (BYTE_SEEK_FORMATS.contains(format)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Reads the packets of the video stream, without decoding them.
     *
     * @param tailOnly
     *            if true, reads just the first packet and the ones from the last
     *            keyframe to the end.
     */
    private PacketScan scan(boolean tailOnly) {
        PacketScan scan = new PacketScan(tailOnly);
        boolean stopped = false;
        if (tailOnly) {
            stopped = readPackets(1, scan);
            if (!stopped) {
                // Seeks to a time after the end, which goes to the last keyframe
                int ret = avformat_seek_file(input, -1, Long.MIN_VALUE, AFTER_END * AV_TIME_BASE, Long.MAX_VALUE, 0);
                if (ret < 0) {
                    stopped = isStopped(ret);
                    scan.setTimeout(stopped);
                    return scan;
                }
            }
        }
        if (!stopped) {
            stopped = readPackets(Long.MAX_VALUE, scan);
        }
        if (!stopped) {
            double streamDuration = stream.duration() == AV_NOPTS_VALUE ? Double.NaN
                    : seconds(stream.duration(), timeBase);
            double formatDuration = input.duration() == AV_NOPTS_VALUE ? Double.NaN
                    : seconds(input.duration(), 1 / (double) AV_TIME_BASE);
            scan.setStoredDurations(streamDuration, formatDuration);
        }
        scan.setTimeout(stopped);
        // Where reading goes on is not known
        positioned = false;
        return scan;
    }

    /**
     * Reads packets until the end of the input, an error, the deadline or the
     * packet of the video stream that comes after maxPackets of them.
     *
     * @return true if it was stopped by the deadline or an interruption.
     */
    private boolean readPackets(long maxPackets, PacketScan scan) {
        if (packet == null && (packet = av_packet_alloc()) == null) {
            return true;
        }
        long count = 0;
        while (true) {
            if (FFmpegLibs.mustStop(deadline)) {
                return true;
            }
            int ret = av_read_frame(input, packet);
            if (ret < 0) {
                return isStopped(ret);
            }
            boolean last = false;
            if (packet.stream_index() == streamIndex) {
                last = count++ >= maxPackets;
                if (!last) {
                    scan.addPacket(packet.pts(), packet.duration(), timeBase, (packet.flags() & AV_PKT_FLAG_KEY) != 0);
                }
            }
            av_packet_unref(packet);
            if (last) {
                return false;
            }
        }
    }

    /**
     * @param ret
     *            error returned by a function that reads the input.
     * @return true if the error comes from the deadline or an interruption.
     */
    private boolean isStopped(int ret) {
        // The interrupt callback makes the reading fail with AVERROR_EXIT
        return ret == AVERROR_EXIT || (ret != AVERROR_EOF && FFmpegLibs.mustStop(deadline));
    }

    /**
     * Opens the file again, to read it from the start.
     */
    private boolean reopen() {
        FFmpegLibs.closeInput(input);
        input = null;
        stream = null;
        if (!openInput(deadline)) {
            return false;
        }
        if (streamIndex >= input.nb_streams()
                || input.streams(streamIndex).codecpar().codec_type() != AVMEDIA_TYPE_VIDEO) {
            FFmpegLibs.closeInput(input);
            input = null;
            return false;
        }
        setStream(streamIndex);
        for (int i = 0; i < input.nb_streams(); i++) {
            input.streams(i).discard(i == streamIndex ? AVDISCARD_NONE : AVDISCARD_ALL);
        }
        positioned = false;
        return true;
    }

    /**
     * @return where the keyframes are, from the packets read or from the index of
     *         the file, or null if it is not known.
     */
    private Keyframes getKeyframes(PacketScan scan) {
        double[] times = scan.getKeyframes();
        if (times != null && times.length > 0) {
            return new Keyframes() {
                @Override
                public double before(double time) {
                    int i = Arrays.binarySearch(times, time + EPSILON);
                    i = i >= 0 ? i : -i - 2;
                    return i >= 0 ? times[i] : Double.NaN;
                }

                @Override
                public double after(double time) {
                    int i = Arrays.binarySearch(times, time - EPSILON);
                    i = i >= 0 ? i : -i - 1;
                    return i < times.length ? times[i] : Double.NaN;
                }
            };
        }
        // An index read from the file, not one built while reading it. That of
        // MOV and MP4 files has all the frames, unless the file is fragmented: then
        // only those of the fragments read.
        int entries = avformat_index_get_entries_count(stream);
        boolean incomplete = input.iformat().name().startsWith("mov,") && info.fps > 0
                && entries < 0.5 * result.duration * info.fps;
        if (isIndexed() && entries > 1 && !incomplete) {
            return new Keyframes() {
                @Override
                public double before(double time) {
                    return getIndexTime((long) Math.floor(time / timeBase + EPSILON), AVSEEK_FLAG_BACKWARD);
                }

                @Override
                public double after(double time) {
                    return getIndexTime((long) Math.ceil(time / timeBase - EPSILON), 0);
                }
            };
        }
        return null;
    }

    private boolean isIndexed() {
        if ((input.iformat().flags() & AVFMT_GENERIC_INDEX) != 0) {
            return false;
        }
        String name = input.iformat().name();
        for (String format : name.split(",")) {
            if (INDEXED_FORMATS.contains(format)) {
                return true;
            }
        }
        return false;
    }

    private double getIndexTime(long ts, int flags) {
        int index = av_index_search_timestamp(stream, ts, flags);
        if (index < 0) {
            return Double.NaN;
        }
        AVIndexEntry entry = avformat_index_get_entry(stream, index);
        if (entry == null || (entry.flags() & AVINDEX_KEYFRAME) == 0) {
            return Double.NaN;
        }
        return entry.timestamp() * timeBase;
    }

    private void openDecoder(int threads) throws IOException {
        AVCodecParameters parameters = stream.codecpar();
        AVCodec codec = avcodec_find_decoder(parameters.codec_id());
        if (codec == null || (decoder = avcodec_alloc_context3(codec)) == null) {
            throw new IOException("No decoder");
        }
        check(avcodec_parameters_to_context(decoder, parameters));
        if (stream.sample_aspect_ratio().num() != 0) {
            decoder.sample_aspect_ratio(stream.sample_aspect_ratio());
        }
        sampleAspectRatio = decoder.sample_aspect_ratio();
        frameRate = av_guess_frame_rate(input, stream, null);
        decoder.pkt_timebase(stream.time_base());
        // The frames are cropped here, so that it is not limited by the
        // alignment of the data
        decoder.apply_cropping(0);
        lowres = lastTry ? 0 : getLowres(codec, parameters);
        decoder.lowres(lowres);
        result.lowres = lowres;
        skipNonRef = NONREF_CODECS.contains(parameters.codec_id());
        AVDictionary options = new AVDictionary();
        av_dict_set(options, "threads", threads > 0 ? String.valueOf(threads) : "auto", 0);
        // Not frame threads: they delay the first frame after seeking until as
        // many are decoded
        av_dict_set(options, "thread_type", "slice", 0);
        if (lastTry) {
            // Also the frames decoded without a keyframe before, or with errors, as
            // older decoders gave: better than no thumbs for a broken video
            av_dict_set(options, "flags", "+output_corrupt", 0);
            av_dict_set(options, "flags2", "+showall", 0);
        }
        int ret = avcodec_open2(decoder, codec, options);
        av_dict_free(options);
        check(ret);

        if (packet == null) {
            packet = av_packet_alloc();
        }
        if (frame == null) {
            frame = av_frame_alloc();
            candidate = av_frame_alloc();
            filtered = av_frame_alloc();
        }
        if (packet == null || frame == null || candidate == null || filtered == null) {
            throw new IOException("Out of memory");
        }
    }

    /**
     * @return the reduced resolution, as a power of 2, at which the decoder can
     *         decode the frames, while keeping them bigger than the thumbs.
     */
    private int getLowres(AVCodec codec, AVCodecParameters parameters) {
        int max = codec.max_lowres();
        if (max <= 0 || !LOWRES_CODECS.contains(parameters.codec_id())) {
            return 0;
        }
        // The thumbs are made after the frames are rotated
        boolean transposed = info.rotation % 180 == 90;
        int width = transposed ? outHeight : outWidth;
        int height = transposed ? outWidth : outHeight;
        int level = 0;
        while (level < max && (parameters.width() >> (level + 1)) >= width
                && (parameters.height() >> (level + 1)) >= height) {
            level++;
        }
        return level;
    }

    private static void check(int ret) throws IOException {
        if (ret < 0) {
            throw new IOException("FFmpeg error " + ret);
        }
    }

    /**
     * Extracts a frame for each slice of the video, in order.
     */
    private void extractFrames(int numThumbs, Keyframes keyframes, FrameSink frameSink) throws IOException {
        double start = result.start;
        double duration = result.duration;
        imprecise = !isIndexed() && (input.iformat().flags() & AVFMT_GENERIC_INDEX) == 0;
        // Frames this close are decoded rather than seeked to: seeking costs
        // the frames dropped after it, e.g. B-frames that refer to earlier ones
        double near = info.fps > 0 ? 4 / info.fps : 0.2;
        // Seeking may not work in broken files: then the video is decoded from the
        // start, without seeking
        boolean sequential = false;
        for (int i = 0; i < numThumbs; i++) {
            if (FFmpegLibs.mustStop(deadline)) {
                result.timeout = FFmpegLibs.isExpired(deadline);
                return;
            }
            // The slice of the video and its center
            double from = start + duration * i / numThumbs;
            double center = start + duration * (i + 0.5) / numThumbs;
            double to = start + duration * (i + 1) / numThumbs;
            if (i == 0) {
                // Not the very first frame, which is often black
                from = (from + center) / 2;
            }

            boolean canContinue = positioned && !endOfDecoder && lastTime < center - EPSILON;
            double seekTo = Double.NaN;
            if (sequential) {
                if (!positioned) {
                    // Nothing more after the end
                    return;
                }
            } else if (pending) {
                // The last frame decoded is after the previous slice: it may be
                // the frame of this one
            } else if (keyframes != null) {
                double before = keyframes.before(center);
                double after = keyframes.after(center);
                boolean beforeInSlice = before >= from - EPSILON;
                boolean afterInSlice = after < to - EPSILON;
                double inSlice = Double.NaN;
                if (beforeInSlice && (!afterInSlice || center - before <= after - center)) {
                    inSlice = before;
                } else if (afterInSlice) {
                    inSlice = after;
                }
                if (!Double.isNaN(inSlice)) {
                    // Decodes just that keyframe, unless the decoder is already
                    // past it or close to it
                    if (!canContinue || inSlice > lastTime + near) {
                        seekTo = inSlice;
                    }
                } else if (!canContinue || (!Double.isNaN(before) && before > lastTime + near)) {
                    // Seeking goes to a keyframe after the current position
                    seekTo = center;
                }
            } else if (!canContinue || center - lastTime > Math.max(MAX_CONTINUE, gop)) {
                // Before the center, to find a keyframe in the slice: seeking may go
                // to any packet, decoding starts at the next keyframe
                seekTo = center - Math.min(MAX_CONTINUE, (to - from) / 2);
            }

            int decoded = result.decoded;
            int seeks = result.seeks;
            if (FFmpegLibs.isVerbose()) {
                System.err.println(String.format(Locale.ROOT,
                        "FFmpeg slice %d of %s: %.3f-%.3f, center %.3f, last %.3f, %s", i, name, from, to, center,
                        lastTime, Double.isNaN(seekTo) ? "goes on" : String.format("seeks to %.3f", seekTo)));
            }
            if (!Double.isNaN(seekTo) && !seek(seekTo) && !canContinue) {
                // Cannot seek and cannot go on
                if (!rewind()) {
                    return;
                }
                sequential = true;
            }
            AVFrame thumb = decodeFrame(from, center, to);
            if (badSeek && !sequential) {
                // Again from the start, decoding all
                if (!rewind()) {
                    return;
                }
                sequential = true;
                result.range += "+sequential";
                thumb = decodeFrame(from, center, to);
            } else if (thumb == null && !sequential && result.seeks > seeks && result.decoded == decoded && endOfDecoder
                    && !result.timeout) {
                // Nothing at all after seeking: again from the start, decoding all
                if (!rewind()) {
                    return;
                }
                sequential = true;
                result.range += "+sequential";
                thumb = decodeFrame(from, center, to);
            }
            if (thumb != null) {
                writeFrameSafely(thumb, frameSink);
            }
            if (endOfFile && endOfDecoder) {
                // Nothing is shown after the last frame
                return;
            }
        }
    }

    /**
     * Extracts frames by their numbers from a video in which nothing was found,
     * opened again without discarding anything.
     */
    private void extractLastTry(int numThumbs, FrameSink frameSink, int threads) throws IOException {
        lastTry = true;
        if (!reopen()) {
            return;
        }
        // Without reduced resolution (some videos, e.g. lossless JPEG, are decoded
        // only at full size) and showing all the frames
        avcodec_free_context(decoder);
        openDecoder(threads);
        PacketScan scan = scan(false);
        if (scan.isTimeout() || scan.getPackets() == 0) {
            return;
        }
        totalFrames = scan.getPackets();
        result.range += "+lasttry";
        extractByNumber(numThumbs, frameSink);
    }

    /**
     * Extracts the frames at the centers of equal slices of the video, by their
     * numbers: decodes all from the start.
     */
    private void extractByNumber(int numThumbs, FrameSink frameSink) throws IOException {
        if (!rewind()) {
            return;
        }
        // By the packets sent to the decoder: a frame may have two, one per field
        long taken = -1;
        for (int i = 0; i < numThumbs; i++) {
            long wanted = (long) ((i + 0.5) * totalFrames / numThumbs);
            if (wanted <= taken) {
                // Fewer frames than thumbs: this one was already taken
                continue;
            }
            skipBeforePacket = wanted - 2 * Math.max(1, decoder.has_b_frames() + 1);
            while (true) {
                if (!receiveFrame(Double.NEGATIVE_INFINITY)) {
                    return;
                }
                if (sentPackets > wanted) {
                    break;
                }
                av_frame_unref(frame);
            }
            taken = sentPackets - 1;
            writeFrameSafely(frame, frameSink);
        }
    }

    /**
     * Extracts frames at equal distances in the file, for a video whose time range
     * is wrong: the first one decoded after each position.
     */
    private void extractByPosition(int numThumbs, FrameSink frameSink) throws IOException {
        long size = length;
        for (int i = 0; i < numThumbs; i++) {
            if (FFmpegLibs.mustStop(deadline)) {
                result.timeout = FFmpegLibs.isExpired(deadline);
                return;
            }
            long position = (long) ((i + 0.5) * size / numThumbs);
            result.seeks++;
            if (avformat_seek_file(input, -1, Long.MIN_VALUE, position, Long.MAX_VALUE, AVSEEK_FLAG_BYTE) < 0) {
                continue;
            }
            long previous = keyPosition;
            resetDecoder(0);
            if (receiveFrame(Double.NEGATIVE_INFINITY)) {
                if (keyPosition >= 0 && keyPosition == previous) {
                    // The same keyframe as for the previous position
                    av_frame_unref(frame);
                } else {
                    writeFrameSafely(frame, frameSink);
                }
            }
        }
    }

    /**
     * Decodes the picture of a stream that has just one, kept apart from the
     * packets of the file.
     */
    private void extractPicture(FrameSink frameSink) throws IOException {
        AVPacket picture = stream.attached_pic();
        if (picture == null || picture.size() <= 0) {
            return;
        }
        resetDecoder(0);
        avcodec_send_packet(decoder, picture);
        avcodec_send_packet(decoder, null);
        endOfInput = true;
        if (receiveFrame(0)) {
            writeFrameSafely(frame, frameSink);
        }
    }

    private boolean seek(double time) {
        if (imprecise) {
            time -= SEEK_MARGIN;
        }
        if (time <= result.start + EPSILON || time < 0) {
            // The start: some demuxers do not seek to negative times (MKV)
            result.seeks++;
            return rewind();
        }
        long ts = (long) Math.floor(time / timeBase + EPSILON);
        result.seeks++;
        int ret = avformat_seek_file(input, streamIndex, Long.MIN_VALUE, ts, ts, 0);
        if (ret < 0) {
            return false;
        }
        resetDecoder(time);
        // Seeking goes to a keyframe before the time asked, except in formats
        // without an index
        seekTarget = imprecise ? Double.NaN : time;
        return true;
    }

    /**
     * Opens the file again, to decode it from the start.
     */
    private boolean rewind() {
        if (!reopen()) {
            return false;
        }
        resetDecoder(result.start);
        return true;
    }

    /**
     * @return how much the first frame after seeking may be after the time asked,
     *         in seconds: seeking may go by decoding times, the keyframe is shown
     *         after the frames decoded before it.
     */
    private double seekTolerance() {
        return Math.max(0.5, info.fps > 0 ? 3 / info.fps : 0);
    }

    private void resetDecoder(double time) {
        avcodec_flush_buffers(decoder);
        seekTarget = Double.NaN;
        badSeek = false;
        if (pending) {
            av_frame_unref(frame);
            pending = false;
        }
        av_frame_unref(candidate);
        positioned = true;
        endOfInput = false;
        endOfFile = false;
        endOfDecoder = false;
        lastTime = Double.NEGATIVE_INFINITY;
        lastPts = AV_NOPTS_VALUE;
        seekTime = time;
        waitKey = !lastTry;
        firstAfterSeek = waitKey;
        // The keyframes seen before seeking say nothing about the interval
        lastKeyTime = Double.NaN;
        skipped = 0;
        sentPackets = 0;
        skipBeforePacket = 0;
    }

    /**
     * Decodes until the frame of a slice: a keyframe in it, up to its center, or
     * the frame shown at its center, i.e. the last one before it. If none was
     * decoded before the center since seeking, the first one after it in the slice.
     *
     * @return the frame, {@link #frame} or {@link #candidate}, or null if there is
     *         none in time.
     */
    private AVFrame decodeFrame(double from, double center, double to) throws IOException {
        double limit = to;
        boolean hasCandidate = false;
        while (true) {
            if (!pending && !receiveFrame(center)) {
                // End of the video, deadline or error
                return hasCandidate ? candidate : null;
            }
            boolean first = firstAfterSeek && !pending;
            firstAfterSeek = false;
            pending = false;
            double time = lastTime;
            if (first && time > seekTarget + seekTolerance()) {
                // Seeking went after the time asked (seen in ASF, MKV)
                av_frame_unref(frame);
                badSeek = true;
                return null;
            }
            if (time <= lastWritten + EPSILON) {
                // Already extracted, or before it
                av_frame_unref(frame);
                continue;
            }
            if (time <= center + EPSILON) {
                boolean keyframe = first || (frame.flags() & AV_FRAME_FLAG_KEY) != 0;
                double duration = frame.duration() > 0 ? frame.duration() * timeBase : 0;
                if ((keyframe && time >= from - EPSILON) || time + duration > center + EPSILON) {
                    if (hasCandidate) {
                        av_frame_unref(candidate);
                    }
                    return frame;
                }
                // Shown at the center if the next one is after it
                av_frame_unref(candidate);
                av_frame_move_ref(candidate, frame);
                hasCandidate = true;
                continue;
            }
            if (hasCandidate) {
                // This one may be the frame of a next slice
                pending = true;
                return candidate;
            }
            // Or the keyframe seeked to, whose time may be in decoding order (AVI)
            if (time < limit || (first && time <= seekTarget + seekTolerance())) {
                return frame;
            }
            pending = true;
            return null;
        }
    }

    /**
     * Decodes the next frame into {@link #frame} and sets its time.
     *
     * @return false if there is none, or the deadline was reached.
     */
    private boolean receiveFrame(double wanted) throws IOException {
        while (true) {
            if (FFmpegLibs.mustStop(deadline)) {
                result.timeout = FFmpegLibs.isExpired(deadline);
                return false;
            }
            int ret = avcodec_receive_frame(decoder, frame);
            if (ret >= 0) {
                result.decoded++;
                setFrameTime();
                return true;
            }
            if (ret == AVERROR_EOF) {
                endOfDecoder = true;
                positioned = false;
                return false;
            }
            if (ret != AVERROR_EAGAIN) {
                // A frame with errors is skipped
                continue;
            }
            if (endOfInput) {
                // Should not happen once the decoder was drained
                endOfDecoder = true;
                positioned = false;
                return false;
            }
            ret = av_read_frame(input, packet);
            if (ret < 0) {
                if (isStopped(ret)) {
                    result.timeout = FFmpegLibs.isExpired(deadline);
                    return false;
                }
                // The frames still in the decoder are taken
                endOfInput = true;
                endOfFile = ret == AVERROR_EOF;
                avcodec_send_packet(decoder, null);
                continue;
            }
            if (packet.stream_index() != streamIndex || packet.size() == 0) {
                // An empty packet would tell the decoder that the input ended
                av_packet_unref(packet);
                continue;
            }
            if (waitKey) {
                if ((packet.flags() & AV_PKT_FLAG_KEY) == 0) {
                    if (skipped++ < MAX_WAIT_KEY) {
                        av_packet_unref(packet);
                        continue;
                    }
                    firstAfterSeek = false;
                }
                waitKey = false;
                keyPosition = packet.pos();
            }
            // Frames long before the one wanted are decoded only if others need
            // them
            boolean early = skipNonRef
                    && ((packet.pts() != AV_NOPTS_VALUE && packet.pts() * timeBase < wanted - SKIP_NONREF)
                            || sentPackets < skipBeforePacket);
            decoder.skip_frame(early ? AVDISCARD_NONREF : AVDISCARD_DEFAULT);
            sentPackets++;
            // Errors are like corrupt packets: skipped
            avcodec_send_packet(decoder, packet);
            av_packet_unref(packet);
        }
    }

    /**
     * Gives the decoded frame its timestamp, in {@link #lastTime}.
     */
    private void setFrameTime() {
        frame.time_base(stream.time_base());
        long pts = frame.best_effort_timestamp();
        if (pts == AV_NOPTS_VALUE && lastPts != AV_NOPTS_VALUE) {
            // No timestamp: follows the previous frame
            pts = lastPts + lastDuration;
        }
        if (pts == AV_NOPTS_VALUE) {
            // The first one after seeking: where it seeked to
            lastTime = seekTime;
            frame.pts((long) Math.floor(seekTime / timeBase));
        } else {
            lastDuration = estimateDuration(pts);
            lastPts = pts;
            frame.pts(pts);
            lastTime = pts * timeBase;
        }
        if ((frame.flags() & AV_FRAME_FLAG_KEY) != 0) {
            if (!Double.isNaN(lastKeyTime) && lastTime > lastKeyTime) {
                gop = Math.max(gop, lastTime - lastKeyTime);
            }
            lastKeyTime = lastTime;
        }
    }

    /**
     * @return the duration of the decoded frame, in the time base of the stream, to
     *         give a timestamp to the next frame if it has none.
     */
    private long estimateDuration(long pts) {
        long diff = lastPts == AV_NOPTS_VALUE ? -1 : pts - lastPts;
        long duration = frame.duration();
        // A duration of 1 is likely made up when the frames are farther apart
        if (duration > 0 && !(duration == 1 && diff > 2)) {
            return duration;
        }
        if (diff > 0) {
            return diff;
        }
        AVRational rate = stream.avg_frame_rate();
        if (rate.num() > 0 && rate.den() > 0) {
            AVRational tb = stream.time_base();
            long frameDuration = av_rescale(1, (long) rate.den() * tb.den(), (long) rate.num() * tb.num());
            if (frameDuration > 0) {
                return frameDuration;
            }
        }
        return Math.max(lastDuration, 1);
    }

    /**
     * Sends the decoded frame through the filters, which rotate and scale it, and
     * gives the result to the sink.
     */
    private void writeFrameSafely(AVFrame frame, FrameSink frameSink) {
        try {
            writeFrame(frame, frameSink);
        } catch (IOException e) {
            // A frame the filters do not take, e.g. from a broken video: the next
            // ones may be fine
            result.errors++;
            if (result.error == null) {
                result.error = e.getMessage();
            }
        }
    }

    private void writeFrame(AVFrame frame, FrameSink frameSink) throws IOException {
        try {
            // Reserved or invalid values, which the filters refuse
            if (frame.colorspace() == AVCOL_SPC_RESERVED || av_color_space_name(frame.colorspace()) == null) {
                frame.colorspace(AVCOL_SPC_UNSPECIFIED);
            }
            if (frame.color_range() < 0 || frame.color_range() >= AVCOL_RANGE_NB) {
                frame.color_range(AVCOL_RANGE_UNSPECIFIED);
            }
            int primaries = frame.color_primaries();
            if (primaries == AVCOL_PRI_RESERVED || primaries == AVCOL_PRI_RESERVED0
                    || av_color_primaries_name(primaries) == null) {
                frame.color_primaries(AVCOL_PRI_UNSPECIFIED);
            }
            int transfer = frame.color_trc();
            if (transfer == AVCOL_TRC_RESERVED || transfer == AVCOL_TRC_RESERVED0
                    || av_color_transfer_name(transfer) == null) {
                frame.color_trc(AVCOL_TRC_UNSPECIFIED);
            }
            if (sampleAspectRatio.num() != 0) {
                frame.sample_aspect_ratio(sampleAspectRatio);
            }
            check(av_frame_apply_cropping(frame, AV_FRAME_CROP_UNALIGNED));

            AVFrameSideData sideData = av_frame_get_side_data(frame, AV_FRAME_DATA_DISPLAYMATRIX);
            int[] frameMatrix = null;
            if (sideData != null && sideData.size() >= 9 * Integer.BYTES) {
                frameMatrix = ints(sideData.data(), 9);
            }
            if (graph == null || format != frame.format() || frameWidth != frame.width()
                    || frameHeight != frame.height() || colorSpace != frame.colorspace()
                    || colorRange != frame.color_range() || alphaMode != frame.alpha_mode()
                    || hasMatrix != (frameMatrix != null) || (hasMatrix && !Arrays.equals(matrix, frameMatrix))) {
                format = frame.format();
                frameWidth = frame.width();
                frameHeight = frame.height();
                colorSpace = frame.colorspace();
                colorRange = frame.color_range();
                alphaMode = frame.alpha_mode();
                hasMatrix = frameMatrix != null;
                // When the matrix is gone, the last one goes on being used
                if (hasMatrix) {
                    matrix = frameMatrix;
                }
                try {
                    buildGraph(frame);
                } catch (IOException e) {
                    // Built again for the next frame
                    if (graph != null) {
                        avfilter_graph_free(graph);
                        graph = null;
                    }
                    throw e;
                }
            }
            // The filters rotate and flip the frame as the matrix tells
            av_frame_remove_side_data(frame, AV_FRAME_DATA_DISPLAYMATRIX);
            double time = frame.pts() * timeBase;
            boolean keyframe = (frame.flags() & AV_FRAME_FLAG_KEY) != 0;
            check(av_buffersrc_add_frame_flags(source, frame,
                    AV_BUFFERSRC_FLAG_PUSH | AV_BUFFERSRC_FLAG_NO_CHECK_FORMAT));

            int ret = av_buffersink_get_frame_flags(sink, filtered, AV_BUFFERSINK_FLAG_NO_REQUEST);
            if (ret == AVERROR_EAGAIN || ret == AVERROR_EOF) {
                return;
            }
            check(ret);
            try {
                if (filtered.format() != AV_PIX_FMT_BGR24 || filtered.width() != outWidth
                        || filtered.height() != outHeight) {
                    throw new IOException("Unexpected frame " + filtered.width() + "x" + filtered.height());
                }
                if (lastTry && isFlat(filtered.plane(0, outHeight))) {
                    // Only a color: what decoders give for frames they could not
                    // decode, e.g. encrypted
                    return;
                }
                frameSink.frame(outWidth, outHeight, filtered.plane(0, outHeight));
                result.frames++;
                lastWritten = Math.max(lastWritten, time);
                if (FFmpegLibs.isVerbose()) {
                    System.err.println(String.format(Locale.ROOT, "FFmpeg frame %d of %s at %.3f s%s", result.frames,
                            name, time, keyframe ? ", keyframe" : ""));
                }
            } finally {
                av_frame_unref(filtered);
            }
        } finally {
            av_frame_unref(frame);
        }
    }

    /**
     * @return true if all the pixels of a packed BGR frame have about the same
     *         color, sampling some of them.
     */
    private boolean isFlat(Plane pixels) {
        int stepX = Math.max(1, outWidth / 64);
        int stepY = Math.max(1, outHeight / 64);
        byte[] row = new byte[outWidth * 3];
        int[] min = { 255, 255, 255 };
        int[] max = { 0, 0, 0 };
        for (int y = 0; y < outHeight; y += stepY) {
            pixels.getRow(y, row, 0, row.length);
            for (int x = 0; x < outWidth; x += stepX) {
                for (int c = 0; c < 3; c++) {
                    int v = row[x * 3 + c] & 0xff;
                    min[c] = Math.min(min[c], v);
                    max[c] = Math.max(max[c], v);
                }
            }
        }
        return max[0] - min[0] <= 4 && max[1] - min[1] <= 4 && max[2] - min[2] <= 4;
    }

    /**
     * Builds the graph of filters for the format of the decoded frame: source,
     * cropping and rotation asked by the file, scaling and conversion to packed
     * BGR, sink.
     */
    private void buildGraph(AVFrame frame) throws IOException {
        if (graph != null) {
            avfilter_graph_free(graph);
            graph = null;
        }
        graph = avfilter_graph_alloc();
        if (graph == null) {
            throw new IOException("Out of memory");
        }
        graph.nb_threads(1);

        source = avfilter_graph_alloc_filter(graph, avfilter_get_by_name("buffer"), "in");
        sink = avfilter_graph_alloc_filter(graph, avfilter_get_by_name("buffersink"), "out");
        AVBufferSrcParameters parameters = av_buffersrc_parameters_alloc();
        if (source == null || sink == null || parameters == null) {
            av_free(parameters);
            throw new IOException("Out of memory");
        }
        parameters.format(format);
        parameters.width(frameWidth);
        parameters.height(frameHeight);
        parameters.time_base(frame.time_base());
        parameters.frame_rate(frameRate);
        if (frame.sample_aspect_ratio().den() > 0) {
            parameters.sample_aspect_ratio(frame.sample_aspect_ratio());
        }
        parameters.color_space(colorSpace);
        parameters.color_range(colorRange);
        parameters.alpha_mode(alphaMode);
        int ret = av_buffersrc_parameters_set(source, parameters);
        av_free(parameters);
        check(ret);
        check(avfilter_init_dict(source, null));
        check(avfilter_init_dict(sink, null));

        String filters = getCropFilter() + getRotationFilters() + "scale=" + outWidth + ":" + outHeight
                + ",format=bgr24";
        AVFilterInOut inputs = new AVFilterInOut();
        AVFilterInOut outputs = new AVFilterInOut();
        try {
            check(avfilter_graph_parse2(graph, filters, inputs, outputs));
            check(avfilter_link(source, 0, inputs.filter_ctx(), inputs.pad_idx()));
            check(avfilter_link(outputs.filter_ctx(), outputs.pad_idx(), sink, 0));
        } finally {
            avfilter_inout_free(inputs);
            avfilter_inout_free(outputs);
        }
        check(avfilter_graph_config(graph));
    }

    /**
     * @return the filter that applies the cropping stored in the file, followed by
     *         a comma, or an empty string if there is none.
     */
    private String getCropFilter() {
        AVPacketSideData cropping = av_packet_side_data_get(stream.codecpar().coded_side_data(),
                stream.codecpar().nb_coded_side_data(), AV_PKT_DATA_FRAME_CROPPING);
        if (cropping == null || cropping.size() < 4 * Integer.BYTES) {
            return "";
        }
        int[] crop = ints(cropping.data(), 4);
        if ((crop[0] | crop[1] | crop[2] | crop[3]) == 0) {
            return "";
        }
        // In the size of the decoded frames
        long top = Integer.toUnsignedLong(crop[0]) >> lowres;
        long bottom = Integer.toUnsignedLong(crop[1]) >> lowres;
        long left = Integer.toUnsignedLong(crop[2]) >> lowres;
        long right = Integer.toUnsignedLong(crop[3]) >> lowres;
        return "crop=w=iw-" + left + "-" + right + ":h=ih-" + top + "-" + bottom + ":x=" + left + ":y=" + top + ",";
    }

    /**
     * @return the filters that rotate and flip the frames as their display matrix
     *         tells, each followed by a comma, as the FFmpeg program does.
     */
    private String getRotationFilters() {
        if (matrix == null) {
            return "";
        }
        // Clockwise, in whole degrees from 0 to 360
        double angle = av_display_rotation_get(matrix);
        angle = -Math.copySign(Math.floor(Math.abs(angle) + 0.5), angle);
        angle -= 360 * Math.floor(angle / 360 + 0.9 / 360);
        if (Math.abs(angle - 90) < 1) {
            return matrix[3] > 0 ? "transpose=cclock_flip," : "transpose=clock,";
        }
        if (Math.abs(angle - 180) < 1) {
            return (matrix[0] < 0 ? "hflip," : "") + (matrix[4] < 0 ? "vflip," : "");
        }
        if (Math.abs(angle - 270) < 1) {
            return matrix[3] < 0 ? "transpose=clock_flip," : "transpose=cclock,";
        }
        if (Math.abs(angle) > 1) {
            return String.format(Locale.ROOT, "rotate=%f*PI/180,", angle);
        }
        if (Math.abs(angle) < 1 && matrix[4] < 0) {
            return "vflip,";
        }
        return "";
    }

    @Override
    public void close() {
        if (graph != null) {
            avfilter_graph_free(graph);
            graph = null;
        }
        if (filtered != null) {
            av_frame_free(filtered);
            filtered = null;
        }
        if (frame != null) {
            av_frame_free(frame);
            frame = null;
        }
        if (candidate != null) {
            av_frame_free(candidate);
            candidate = null;
        }
        if (packet != null) {
            av_packet_free(packet);
            packet = null;
        }
        if (decoder != null) {
            avcodec_free_context(decoder);
            decoder = null;
        }
        if (input != null) {
            FFmpegLibs.closeInput(input);
            input = null;
        }
        arena.close();
    }
}
