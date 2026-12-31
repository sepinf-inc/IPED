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
import static iped.engine.task.video.FFmpegApi.av_packet_get_side_data;
import static iped.engine.task.video.FFmpegApi.av_packet_new_side_data;
import static iped.engine.task.video.FFmpegApi.av_packet_side_data_get;
import static iped.engine.task.video.FFmpegApi.av_packet_unref;
import static iped.engine.task.video.FFmpegApi.av_pix_fmt_count_planes;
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
import static iped.engine.task.video.FFmpegApi.bytes;
import static iped.engine.task.video.FFmpegApi.ints;
import static iped.engine.task.video.FFmpegApi.putBytes;
import static iped.engine.task.video.FFmpegHeaders.AVCOL_PRI_RESERVED;
import static iped.engine.task.video.FFmpegHeaders.AVCOL_PRI_RESERVED0;
import static iped.engine.task.video.FFmpegHeaders.AVCOL_PRI_UNSPECIFIED;
import static iped.engine.task.video.FFmpegHeaders.AVCOL_RANGE_NB;
import static iped.engine.task.video.FFmpegHeaders.AVCOL_RANGE_UNSPECIFIED;
import static iped.engine.task.video.FFmpegHeaders.AVCOL_SPC_RESERVED;
import static iped.engine.task.video.FFmpegHeaders.AVCOL_SPC_UNSPECIFIED;
import static iped.engine.task.video.FFmpegHeaders.AVCOL_TRC_LINEAR;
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
import static iped.engine.task.video.FFmpegHeaders.AVPALETTE_SIZE;
import static iped.engine.task.video.FFmpegHeaders.AVSEEK_FLAG_BACKWARD;
import static iped.engine.task.video.FFmpegHeaders.AVSEEK_FLAG_BYTE;
import static iped.engine.task.video.FFmpegHeaders.AV_BUFFERSINK_FLAG_NO_REQUEST;
import static iped.engine.task.video.FFmpegHeaders.AV_BUFFERSRC_FLAG_NO_CHECK_FORMAT;
import static iped.engine.task.video.FFmpegHeaders.AV_BUFFERSRC_FLAG_PUSH;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_CAP_FRAME_THREADS;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_AMV;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_DVVIDEO;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_FLV1;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_H263;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_H263P;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_H264;
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_ID_HEVC;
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
import static iped.engine.task.video.FFmpegHeaders.AV_CODEC_PROP_INTRA_ONLY;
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
import static iped.engine.task.video.FFmpegHeaders.AV_PKT_DATA_PALETTE;
import static iped.engine.task.video.FFmpegHeaders.AV_PKT_FLAG_DISCARD;
import static iped.engine.task.video.FFmpegHeaders.AV_PKT_FLAG_KEY;
import static iped.engine.task.video.FFmpegHeaders.AV_TIME_BASE;
import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.awt.Dimension;
import java.io.Closeable;
import java.io.DataInput;
import java.io.DataOutput;
import java.io.File;
import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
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
    static final Set<Integer> NONREF_CODECS = Set.of(AV_CODEC_ID_H264, AV_CODEC_ID_MPEG1VIDEO,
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
     * Most memory for the frames kept until the number of frames is known, when
     * they are taken by their numbers, in bytes.
     */
    private static final long MAX_KEPT_BYTES = 64L << 20;

    /**
     * Packets read after seeking, at most, before decoding without waiting for a
     * keyframe.
     */
    private static final int MAX_WAIT_KEY = 600;

    /**
     * Errors in a row after which reading the packets stops. A demuxer gives an
     * error at a damaged part of a file, and may find the packets after it if it
     * goes on.
     */
    private static final int MAX_READ_ERRORS = 100;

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
     * Formats of raw video streams, which are read from any position: their frames
     * are found by their start codes. Seeking by time reads them from the start, as
     * they have no index. Without timestamps, their frames are taken by their
     * numbers, seeking to the positions of the keyframes.
     */
    private static final Set<String> RAW_FORMATS = Set.of("h264", "hevc", "vvc", "mpegvideo", "m4v", "h261", "h263");

    /**
     * Frames this close, when they are taken by their numbers, are decoded rather
     * than seeked to.
     */
    private static final int NEAR_FRAMES = 4;

    /**
     * Fewest frames per slice of a raw stream for which its frames are taken by
     * seeking to its keyframes, instead of decoding all. Seeking to a keyframe
     * skips the frames decoded after it but shown before it, which could leave a
     * short slice without a frame.
     */
    private static final int MIN_SLICE_FRAMES = 32;

    /**
     * Most palettes kept, of a video whose palette changes.
     */
    private static final int MAX_PALETTES = 256;

    /**
     * Time decoded after a black frame decoded first after seeking, to take a later
     * one, in seconds. The decoder of VC-1 image slideshows clears the picture it
     * had when seeking: the next one fades in from black, in a second.
     */
    private static final double BLACK_SKIP = 1.5;

    /**
     * Most bytes of a tag that are used, e.g. of the lyrics of a song.
     */
    private static final int MAX_TAG = 1 << 20;

    /**
     * Highest value of the colors of a black thumb.
     */
    private static final int MAX_BLACK = 24;

    /**
     * Frames per second above which the average told by FFmpeg is not believed.
     */
    private static final long MAX_AVERAGE_RATE = 1000;

    /**
     * Frames decoded per thumb, on average, from which the decoding is dense, if
     * the decoder can have frame threads and its slice threads cannot decode the
     * frames in parallel: no frame is skipped, and the decoder has frame threads if
     * it may have several. They decode the frames that follow a keyframe in
     * parallel, as slice threads cannot in most streams (one slice per frame), but
     * each seek costs as many frames as threads, decoded and dropped: for videos
     * whose thumbs are the keyframes seeked to, slice threads are faster. Frame
     * threads read packets ahead, so they would skip other frames: none are, for
     * the same thumbs with any number of threads.
     */
    private static final double DENSE_MIN = 4;

    /**
     * Most memory for the pictures that the frame threads of a decoder have at the
     * same time, in bytes: 16 threads up to 8K.
     */
    private static final long MAX_THREADS_BYTES = 1L << 31;

    /**
     * Pixels decoded for all the thumbs of a video, at most, for which its decoder
     * has one thread: about a second of work. Several threads may conceal the
     * errors of a damaged video in another way each time, and it also changes with
     * how many they are, which depends on what else is being processed: its thumbs
     * would not be the same when the evidence is processed again.
     */
    private static final double ONE_THREAD_PIXELS = 200e6;

    /**
     * Codecs that may have any threads: no damaged video was seen to change with
     * them, as their decoders conceal nothing, and they are slow with just one.
     */
    private static final Set<String> MANY_THREADS_CODECS = Set.of("av1", "vvc");

    /**
     * Lowest average bit rate of a video, in bits per second, below which its time
     * range is taken as wrong, when it is long.
     */
    private static final double MIN_BIT_RATE = 16000;

    /**
     * Option of the scale filter that converts the frames of linear light, as those
     * of the ProRes RAW decoder since FFmpeg 9, to the transfer function of usual
     * screens. Without it they look almost black.
     */
    private static final String FROM_LINEAR = ":out_transfer=bt709";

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
     * Options for a file in which most of the packets were discarded as corrupt.
     */
    private static final Map<String, String> KEEP_CORRUPT_OPTIONS = Map.of("scan_all_pmts", "1");

    /**
     * Options for an AVI file whose index has fewer frames than its header, e.g.
     * the OpenDML index of an interrupted recording: the chunks are read instead.
     */
    private static final Map<String, String> NO_INDEX_OPTIONS = Map.of( //
            "scan_all_pmts", "1", //
            "fflags", "+discardcorrupt+ignidx");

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

        /**
         * @return the time to seek to, so that decoding starts at a keyframe.
         */
        default double seekTime(double keyframe) {
            return keyframe;
        }
    }

    /**
     * The keyframes whose times are given, in order.
     */
    private static class KeyframeTimes implements Keyframes {
        private final double[] times;

        KeyframeTimes(double[] times) {
            this.times = times;
        }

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
    }

    /**
     * A palette of a video with 8-bit colors, given by the demuxer on a packet, at
     * a position in the file.
     */
    private static final class Palette {
        final long position;
        final byte[] colors;

        Palette(long position, byte[] colors) {
            this.position = position;
            this.colors = colors;
        }
    }

    /**
     * The time range of a video without its gaps longer than a slice, e.g. between
     * the parts of a recording or around a damaged part: the slices in them would
     * show no new frame.
     */
    private static final class Timeline {

        /**
         * Tells where the gaps are.
         */
        private interface Gaps {

            /**
             * As {@link PacketScan#getGaps}.
             */
            List<double[]> get(double start, double end, double minDuration, double minGap);
        }

        // Parts of the time range that are kept, in seconds
        private final double[] starts;
        private final double[] ends;
        private final double length;

        /**
         * @param finder
         *            null if it is not known where the gaps are.
         * @param minDuration
         *            the frames last at least this, in seconds, when their duration is
         *            not known.
         */
        Timeline(double start, double end, Gaps finder, double minDuration, int numThumbs) {
            List<double[]> gaps = List.of();
            double length = end - start;
            if (finder != null) {
                // Without a gap, the slices are shorter: some gaps that were not
                // longer than a slice may be now
                for (int round = 0; round < 4; round++) {
                    List<double[]> found = finder.get(start, end, minDuration, length / numThumbs);
                    double left = end - start;
                    for (double[] gap : found) {
                        left -= gap[1] - gap[0];
                    }
                    if (left < (end - start) / 1000 || found.size() == gaps.size()) {
                        // Almost nothing left: frames without a duration that are
                        // far apart, not gaps
                        break;
                    }
                    gaps = found;
                    length = left;
                }
            }
            starts = new double[gaps.size() + 1];
            ends = new double[gaps.size() + 1];
            starts[0] = start;
            for (int i = 0; i < gaps.size(); i++) {
                ends[i] = gaps.get(i)[0];
                starts[i + 1] = gaps.get(i)[1];
            }
            ends[gaps.size()] = end;
            this.length = length;
        }

        boolean hasGaps() {
            return starts.length > 1;
        }

        /**
         * @param fraction
         *            of the time range without its gaps, from 0 to 1.
         * @return the time at that fraction, in seconds.
         */
        double getTime(double fraction) {
            double position = fraction * length;
            for (int i = 0; i < starts.length - 1; i++) {
                double part = ends[i] - starts[i];
                if (position <= part) {
                    return starts[i] + position;
                }
                position -= part;
            }
            return Math.min(starts[starts.length - 1] + position, ends[ends.length - 1]);
        }
    }

    /**
     * Finds the gaps of a big file whose format can seek to any position, and of
     * which only the start and the end were read: the parts of the file that take
     * more time than a gap are divided until just one is left to be read. Without a
     * gap, a few reads are enough: less than the thumbs. A part of the file without
     * video is read once, about, e.g. just sound for minutes: if it takes too long,
     * the gap is not found.
     */
    private final class SeekedGaps implements Timeline.Gaps {

        /**
         * Bytes of a part that is read, instead of being divided.
         */
        private static final long PART = 512 << 10;

        /**
         * Bytes read after the end of a part, as a packet that starts in it ends later.
         */
        private static final long MARGIN = 1 << 20;

        /**
         * Packets read at a position to know its time: a few, as the timestamps of some
         * may be damaged. As frames shown earlier may come after others, it is not exact,
         * but by less than the tolerance, in seconds.
         */
        private static final int TIME_PACKETS = 5;
        private static final double TOLERANCE = 1;

        // Time range of the file
        private final double fileStart;
        private final double fileEnd;
        // Time at each position, NaN if it is not known, and packets of each part
        private final Map<Long, Double> times = new HashMap<>();
        private final Map<Long, PacketScan> parts = new HashMap<>();
        // At most a part of the time given to extract the frames
        private final long limit = System.nanoTime() + (deadline - System.nanoTime()) / 6;
        // If nothing else is read, as the frames are already being decoded
        private boolean closed;

        SeekedGaps(double fileStart, double fileEnd) {
            this.fileStart = fileStart;
            this.fileEnd = fileEnd;
        }

        @Override
        public List<double[]> get(double start, double end, double minDuration, double minGap) {
            // Shorter ones are not worth the reads: they leave a thumb or two out
            double least = Math.max(2 * minGap, 10 * minDuration);
            List<double[]> found = new ArrayList<>();
            long extractionDeadline = deadline;
            if (!closed) {
                // Also of each read
                deadline = limit;
                FFmpegLibs.setDeadline(deadline);
            }
            try {
                find(0, fileStart, length, fileEnd, minDuration, least, found);
            } finally {
                readLimit = Long.MAX_VALUE;
                deadline = extractionDeadline;
                FFmpegLibs.setDeadline(deadline);
            }
            List<double[]> gaps = new ArrayList<>();
            for (double[] gap : found) {
                double from = Math.max(start, gap[0]);
                double to = Math.min(end, gap[1]);
                if (to - from >= least) {
                    gaps.add(new double[] { from, to });
                }
            }
            return gaps;
        }

        /**
         * Must be called before decoding: nothing else is read after it.
         *
         * @return false if the file can't be read anymore.
         */
        boolean close() {
            closed = true;
            // A read that was stopped may leave the input in any state
            return !FFmpegLibs.isExpired(limit) || reopen();
        }

        private boolean mustStop() {
            return closed || FFmpegLibs.mustStop(deadline);
        }

        private void find(long from, double fromTime, long to, double toTime, double minDuration, double minGap,
                List<double[]> gaps) {
            if (toTime - fromTime < minGap) {
                return;
            }
            if (to - from <= PART) {
                PacketScan part = getPart(from, to);
                if (part != null) {
                    gaps.addAll(part.getGaps(fromTime, toTime, minDuration, minGap));
                    double last = part.getEnd() + minDuration;
                    if (last > fromTime && toTime - last >= minGap) {
                        // Up to the first frame after this part
                        gaps.add(new double[] { last, toTime });
                    }
                }
                return;
            }
            long middle = from + (to - from) / 2;
            double time = getTime(middle, to, toTime);
            // Else the times go back, or are not known there
            if (time >= fromTime - TOLERANCE && time <= toTime + TOLERANCE) {
                time = Math.max(fromTime, Math.min(toTime, time));
                find(from, fromTime, middle, time, minDuration, minGap, gaps);
                find(middle, time, to, toTime, minDuration, minGap, gaps);
            }
        }

        /**
         * @param toTime
         *            that of the first frame after a later position: also of this one, if
         *            there is none between them.
         */
        private double getTime(long position, long to, double toTime) {
            Double time = times.get(position);
            if (time == null) {
                if (mustStop()) {
                    return Double.NaN;
                }
                PacketScan scan = new PacketScan(false);
                readLimit = to + MARGIN;
                if (!seekToPosition(position) || readPackets(TIME_PACKETS, Long.MAX_VALUE, scan)) {
                    time = Double.NaN;
                } else {
                    time = scan.getPackets() == 0 ? toTime : scan.getMiddleTime();
                }
                times.put(position, time);
            }
            return time;
        }

        private PacketScan getPart(long from, long to) {
            PacketScan part = parts.get(from);
            if (part == null && !mustStop()) {
                part = new PacketScan(false);
                readLimit = to + MARGIN;
                if (!seekToPosition(from) || readPackets(Long.MAX_VALUE, to, part)) {
                    return null;
                }
                parts.put(from, part);
            }
            return part;
        }
    }

    // Closed with the video, if it is a file, else null
    private final Closeable file;
    private final FFmpegLibs.Reader reader;
    private final String name;
    private final long length;
    // Position from which nothing is read, as if the file ended there
    private long readLimit = Long.MAX_VALUE;
    // Native memory used while the video is open
    private final Arena arena = Arena.ofConfined();
    private AVFormatContext input;
    private int streamIndex = -1;
    private AVStream stream;
    private double timeBase;
    private final Info info = new Info();
    private boolean lastTry;
    // If the index of the file is ignored, as it lacks frames
    private boolean noIndex;
    // If the packets flagged as corrupt are read too, as they are most of them
    private boolean keepCorrupt;

    // Extraction
    private ExtractResult result;
    private long deadline;
    // If the deadline is already that of extracting the frames
    private boolean extracting;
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
    // Numbers and positions in the file of key packets of a raw stream whose
    // frames are taken by their numbers, to seek to them: null if it cannot
    private long[] keyNumbers;
    private long[] keyPositions;
    // If the packets sent to the decoder are given their numbers, which the
    // frames decoded from them get, and the number of the next one: -1 if it is
    // not known
    private boolean numbered;
    private long nextNumber = -1;
    // Number of the last frame decoded, -1 if it is not known, of the frame
    // returned by decodeNumbered, and of the last frame extracted
    private long frameNumber = -1;
    private long thumbNumber;
    private long lastWrittenNumber = -1;
    // If a frame without a number was decoded when the packets are numbered
    private boolean numberLost;
    // Number of the key packet seeked to, -1 if none, and if the first frame
    // decoded after it was far after it: its keyframe is not decoded at once,
    // e.g. a recovery point of a video refreshed gradually
    private long seekNumber = -1;
    private boolean lateKeys;
    // Palettes of the video: the demuxers give one only once, with the first
    // packet read after opening the file or after a change, so the decoder
    // gets it again after seeking
    private final List<Palette> palettes = new ArrayList<>();
    private boolean needPalette;
    // Size of the side data of a packet, a native size_t
    private MemorySegment sideDataSize;
    // If the packets flagged as keyframes are checked by the decoder, as almost
    // all of them are, and if one was not a keyframe
    private boolean validateKeys;
    private boolean badKeys;
    // If the frame returned by decodeFrame is the first one decoded after
    // seeking, and where such a frame is kept if it is black, while a better one
    // is looked for
    private boolean thumbFirst;
    private AVFrame blackThumb;
    // Packets sent to the decoder since the start, and the number before which
    // the frames that others do not need are skipped
    private long sentPackets;
    private long skipBeforePacket;
    // If the frames are taken at equal distances in the file, because its time
    // range is wrong
    private boolean byPosition;
    // Where the keyframes are, null if it is not known, and the first one
    private Keyframes keyframes;
    private double firstKeyframe = Double.NaN;

    // Decoding position
    private boolean positioned;
    private boolean endOfInput;
    private boolean endOfFile;
    // Errors in a row reading the packets
    private int readErrors;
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
    // If it can seek further back when there is no keyframe near, and if there was
    // none
    private boolean canGoBack;
    private boolean noKey;
    // Latest time of the packets of the video read since the last seek, or NaN, and
    // the longest time without any between them, in seconds
    private double packetTime = Double.NaN;
    private double gapStart;
    private double gapEnd;
    private boolean skipNonRef;
    // If the decoding of this video may be dense (see DENSE_MIN)
    private boolean denseAllowed;
    // Threads given for the decoder, if the decoding is dense (see DENSE_MIN) and
    // from the next seek if decided while extracting, the frame threads for it, if
    // the codec can have them and if the decoder open has them
    private int decoderThreads;
    private boolean dense;
    private boolean densePending;
    private int frameThreadCount;
    private boolean frameThreadsAllowed;
    private boolean frameThreads;
    // If all the packets of the scan have presentation times (see
    // PacketScan.hasPresentationTimes): needed by frame threads when frames are
    // extracted by their times
    private boolean presentationTimes;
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
    // Time of the keyframe the last seek goes to, which the first frame decoded
    // must not be before, NaN if it is not checked
    private double seekKey = Double.NaN;
    // If decoding started at the start of the video, without seeking
    private boolean fromStart;
    // Time range of the packets, NaN if it was not read from them: a frame
    // decoded far outside it has a wrong timestamp
    private double packetStart = Double.NaN;
    private double packetEnd = Double.NaN;

    private FFmpegVideo(Closeable file, FFmpegLibs.Reader reader, String name, long length) {
        this.file = file;
        this.reader = new FFmpegLibs.Reader() {

            @Override
            public long size() {
                return reader.size();
            }

            @Override
            public int read(long position, byte[] buffer, int length) throws IOException {
                return position >= readLimit ? -1
                        : reader.read(position, buffer, (int) Math.min(length, readLimit - position));
            }
        };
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
        FFmpegLibs.FileReader reader;
        try {
            reader = new FFmpegLibs.FileReader(file);
        } catch (IOException e) {
            FFmpegLibs.log("Not opened", e);
            return null;
        }
        return open(new FFmpegVideo(reader, reader, file.getName(), reader.size()), timeout);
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
            if (video.info.width <= 0 || video.info.height <= 0) {
                // Maybe because all that tells it was discarded as corrupt
                video.reopenForLastTry(deadline);
            }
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
        Map<String, String> options = lastTry ? LAST_TRY_OPTIONS : noIndex ? NO_INDEX_OPTIONS
                : keepCorrupt ? KEEP_CORRUPT_OPTIONS : OPTIONS;
        if (lastTry && noIndex) {
            options = new HashMap<>(options);
            options.put("fflags", "+ignidx");
        }
        input = FFmpegLibs.openInput(reader, name, null, options, deadline);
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
        int index = findVideoStream(input);
        if (index >= 0) {
            setStream(index);
        }
    }

    /**
     * @return the index of the video stream that FFmpeg finds best among those it can
     *         decode, a picture, e.g. a cover, only if there is no video, or a
     *         negative number if there is none.
     */
    static int findVideoStream(AVFormatContext input) {
        int index;
        try (Arena arena = Arena.ofConfined()) {
            // With a pointer for its decoder, it chooses among those that have one
            index = av_find_best_stream(input, AVMEDIA_TYPE_VIDEO, -1, -1, arena.allocate(ADDRESS), 0);
        }
        if (index >= 0 && isPicture(input.streams(index))) {
            for (int i = 0; i < input.nb_streams(); i++) {
                AVStream other = input.streams(i);
                if (other.codecpar().codec_type() == AVMEDIA_TYPE_VIDEO && !isPicture(other)
                        && avcodec_find_decoder(other.codecpar().codec_id()) != null) {
                    index = i;
                    break;
                }
            }
        }
        return index;
    }

    static boolean isPicture(AVStream stream) {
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
        } else if (rate.num() > MAX_AVERAGE_RATE * rate.den()) {
            // Wrong, e.g. that of raw DV files is the one of their timestamps
            rate = av_guess_frame_rate(input, stream, null);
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

    /**
     * Opens the file again without discarding anything, for a file in which no
     * video was found, or whose size is not known: then it goes on so, if a video
     * is found.
     */
    private void reopenForLastTry(long deadline) {
        if (FFmpegLibs.mustStop(deadline)) {
            return;
        }
        FFmpegLibs.closeInput(input);
        input = null;
        stream = null;
        streamIndex = -1;
        lastTry = true;
        if (openInput(deadline)) {
            info.tags.clear();
            chooseStream();
            readInfo();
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
    static int getRotation(AVCodecParameters parameters) {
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

    static void putTags(AVDictionary dictionary, Map<String, String> tags) {
        AVDictionaryEntry entry = null;
        while ((entry = av_dict_iterate(dictionary, entry)) != null) {
            String key = entry.key().trim();
            String value = entry.value(MAX_TAG).trim();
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
        dense = false;
        densePending = false;
        frameThreadCount = 0;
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
        extracting = false;
        PacketScan scan = readTimeRange(timeout);
        result.rangeMs = (System.nanoTime() - begin) / 1000000;
        if (input == null) {
            result.timeout = FFmpegLibs.isExpired(deadline);
            return result;
        }

        begin = System.nanoTime();
        if (!extracting) {
            setDeadline(timeout);
        }
        if (!(result.duration > 0)) {
            if (!lastTry && !scan.isTimeout()) {
                // Maybe because all the packets were discarded as corrupt
                try {
                    extractLastTry(numThumbs, frameSink, threads);
                } finally {
                    result.extractMs = (System.nanoTime() - begin) / 1000000;
                }
            }
            return result;
        }
        try {
            boolean byKeys = !byPosition && keyNumbers != null && keyNumbers.length > 1
                    && totalFrames >= (long) MIN_SLICE_FRAMES * numThumbs;
            Keyframes keyframes = byPosition || byKeys || totalFrames > 0 ? null : getKeyframes(scan);
            presentationTimes = scan.hasPresentationTimes();
            denseAllowed = canFrameThreads(avcodec_find_decoder(stream.codecpar().codec_id())) && !hasWavefronts();
            threads = limitThreads(numThumbs, threads, byKeys, keyframes, scan);
            setDense(numThumbs, threads, byKeys, keyframes);
            openDecoder(threads);
            if (byPosition) {
                extractByPosition(numThumbs, frameSink);
            } else if (byKeys) {
                extractByKeyframes(numThumbs, frameSink);
            } else if (totalFrames > 0) {
                extractByNumber(numThumbs, 0, frameSink);
            } else {
                extractFrames(numThumbs, keyframes, scan, frameSink);
            }
            if (result.frames == 0 && !lastTry && !result.timeout && !FFmpegLibs.mustStop(deadline)) {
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
     *
     * @param timeout
     *            of extracting the frames, which starts here if reading the packets
     *            took all the time given for it.
     */
    private PacketScan readTimeRange(int timeout) {
        PacketScan scan;
        boolean raw = isRaw();
        if (length < TAIL_SCAN_MIN_LENGTH || raw) {
            // Seeking to the end of a raw stream would read all of it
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
                if (reopen()) {
                    scan = scan(false);
                    result.range = "tail+full";
                } else if (!goBack(timeout)) {
                    return scan;
                }
            }
        }
        if (isIndexShort(scan) && !FFmpegLibs.mustStop(deadline)) {
            // The chunks of the file are read instead of its index
            noIndex = true;
            PacketScan chunks = reopen() ? scan(false) : null;
            if (chunks != null && chunks.getPackets() > scan.getPackets()) {
                scan = chunks;
                result.range += "+noindex";
            } else {
                // Nothing more, or there was no time to find it
                noIndex = false;
                if (!goBack(timeout)) {
                    return scan;
                }
            }
        }
        if (isCutShort(scan) && !extracting && !FFmpegLibs.mustStop(deadline)) {
            // Maybe because the others were discarded as corrupt: e.g. one sample
            // of a damaged size takes the rest of the file with it
            keepCorrupt = true;
            PacketScan all = reopen() ? scan(false) : null;
            if (all != null && all.getPackets() > 1.2 * scan.getPackets() + 2) {
                scan = all;
                result.range += "+corrupt";
            } else {
                // Nothing more, or there was no time to find it
                keepCorrupt = false;
                if (!goBack(timeout)) {
                    return scan;
                }
            }
        }
        double start = scan.getStart();
        double end = scan.isComplete() ? scan.getEnd() : Double.NaN;
        boolean valid = !Double.isNaN(start) && end > start;
        // Timestamps that go back and forth do not tell where the frames are,
        // except in MPEG transport and program streams, whose discontinuities
        // are taken as they come
        boolean disordered = !scan.isTailOnly() && scan.isDisordered() && !canSeekBytes();
        if (FFmpegLibs.isVerbose()) {
            System.err.println(String.format(Locale.ROOT,
                    "FFmpeg packets of %s: %d, %.3f-%.3f s, from the first keyframe %.3f, %d timestamps back", name,
                    scan.getPackets(), start, end, scan.getKeyStart(), scan.getBackward()));
        }
        // Also a raw stream too long to be read in time
        if ((!valid || !isPlausible(end - start, scan)) && (canSeekBytes() || (raw && scan.isTimeout()))) {
            byPosition = true;
            result.range += "+positions";
            result.duration = length;
        } else if (valid && !disordered) {
            packetStart = start;
            packetEnd = end;
            // Decoding starts at a keyframe: nothing is shown before the first
            // one, except the frames shown before it but decoded after it, e.g.
            // in a video cut from a longer one
            double keyStart = scan.getKeyStart();
            if (!scan.isTailOnly() && keyStart > start && keyStart < end) {
                start = keyStart;
            }
            result.start = start;
            result.duration = end - start;
        } else if (!scan.isTailOnly() && !scan.isTimeout() && scan.getPackets() > 0) {
            // No timestamps, as in raw streams, or not in order: the frames are
            // taken by their numbers
            totalFrames = scan.getPackets();
            result.range += "+frames";
            result.duration = totalFrames;
            if (raw) {
                keyNumbers = scan.getKeyNumbers();
                keyPositions = scan.getKeyPositions();
            }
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

    /**
     * @return true if an AVI file was read through an index that has much fewer
     *         frames than its header tells and that ends long before the file, e.g.
     *         the OpenDML index of an interrupted recording, whose other frames are
     *         in the file.
     */
    private boolean isIndexShort(PacketScan scan) {
        if (noIndex || scan.isTailOnly() || scan.isTimeout() || !input.iformat().name().equals("avi")) {
            return false;
        }
        return stream.nb_frames() > 2 * scan.getPackets() + 2 && scan.getEndPosition() < length / 2;
    }

    /**
     * @return true if all the packets were read and they end long before the
     *         duration stored in the file.
     */
    private boolean isCutShort(PacketScan scan) {
        return !lastTry && !noIndex && !scan.isTailOnly() && !scan.isTimeout() && info.durationMs > 0
                && scan.getTimedPackets() > 0 && scan.getEnd() - scan.getStart() < 0.5 * info.durationMs / 1000.0;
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

    private boolean isRaw() {
        return RAW_FORMATS.contains(input.iformat().name());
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
            stopped = readPackets(1, Long.MAX_VALUE, scan);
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
            stopped = readPackets(Long.MAX_VALUE, Long.MAX_VALUE, scan);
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
     * Reads packets until the end of the input, an error, the deadline, the packet
     * of the video stream that comes after maxPackets of them, or the one that is
     * at a position of the file or after it, which is also added.
     *
     * @return true if it was stopped by the deadline or an interruption.
     */
    private boolean readPackets(long maxPackets, long endPosition, PacketScan scan) {
        if (packet == null && (packet = av_packet_alloc()) == null) {
            return true;
        }
        long count = 0;
        int errors = 0;
        while (true) {
            if (FFmpegLibs.mustStop(deadline)) {
                return true;
            }
            int ret = av_read_frame(input, packet);
            if (ret < 0) {
                if (isStopped(ret) || ++errors > MAX_READ_ERRORS || FFmpegLibs.isEnd(input, ret)) {
                    return isStopped(ret);
                }
                // A damaged part: there may be packets after it
                continue;
            }
            errors = 0;
            boolean last = false;
            if (packet.stream_index() == streamIndex) {
                keepPalette();
                // Those that are not shown are not counted: a tail scan needs one
                // that is
                boolean discard = (packet.flags() & AV_PKT_FLAG_DISCARD) != 0;
                last = count >= maxPackets;
                if (!last) {
                    boolean keyframe = (packet.flags() & AV_PKT_FLAG_KEY) != 0;
                    scan.addPacket(packet.pts(), packet.dts(), packet.duration(), timeBase, keyframe, discard);
                    scan.addPosition(packet.pos(), packet.size(), keyframe);
                    if (!discard) {
                        count++;
                    }
                    last = packet.pos() >= endPosition;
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
     * Opens the file again as it was, to use what was already read of it after
     * trying to read more. If that took all the time given for it, e.g. in a slow
     * evidence, the time to extract the frames starts now: what is known is enough.
     */
    private boolean goBack(int timeout) {
        if (!FFmpegLibs.isExpired(deadline) && reopen()) {
            return true;
        }
        if (!FFmpegLibs.isExpired(deadline)) {
            return false;
        }
        setDeadline(timeout);
        extracting = true;
        return reopen();
    }

    /**
     * @return where the keyframes are, from the packets read or from the index of
     *         the file, or null if it is not known.
     */
    private Keyframes getKeyframes(PacketScan scan) {
        double[] times = scan.getKeyframes();
        if (times != null && times.length > 0) {
            return new KeyframeTimes(times);
        }
        // An index read from the file, not one built while reading it. That of
        // MOV and MP4 files has all the frames, unless the file is fragmented: then
        // only those of the fragments read.
        int entries = avformat_index_get_entries_count(stream);
        boolean mov = input.iformat().name().startsWith("mov,");
        boolean incomplete = mov && info.fps > 0 && entries < 0.5 * result.duration * info.fps;
        if (isIndexed() && entries > 1 && !incomplete) {
            // Its keyframes are kept: the file is opened again to go back to its
            // start, and then some demuxers, as that of Matroska, read its index
            // only when they seek
            double[] indexed = getIndexKeyframes(entries);
            if (indexed.length > 0) {
                return new KeyframeTimes(indexed) {
                    @Override
                    public double seekTime(double keyframe) {
                        if (!mov) {
                            return keyframe;
                        }
                        // The index of MOV and MP4 files has decoding times, but their
                        // demuxer seeks by presentation times, to the last keyframe shown
                        // at or before the time asked. A keyframe followed by B-frames is
                        // shown after its decoding time, so that time would seek to the
                        // keyframe before it. Just before the next keyframe, it is this one.
                        double next = after(keyframe + 2 * EPSILON);
                        return Double.isNaN(next) ? keyframe + MAX_CONTINUE : Math.max(keyframe, next - timeBase);
                    }
                };
            }
        }
        return null;
    }

    /**
     * @return the times of the keyframes in the index of the file, in seconds and
     *         in order.
     */
    private double[] getIndexKeyframes(int entries) {
        double[] times = new double[Math.min(entries, 1024)];
        int count = 0;
        for (int i = 0; i < entries; i++) {
            AVIndexEntry entry = avformat_index_get_entry(stream, i);
            if (entry != null && (entry.flags() & AVINDEX_KEYFRAME) != 0) {
                if (count == times.length) {
                    times = Arrays.copyOf(times, count * 2);
                }
                times[count++] = entry.timestamp() * timeBase;
            }
        }
        times = Arrays.copyOf(times, count);
        Arrays.sort(times);
        return times;
    }

    /**
     * @return true if almost all the packets are flagged as keyframes in a video
     *         whose codec is not intra-only: the flags may tell nothing, e.g. in
     *         raw H.263 or in AVI files with a broken index. Then the decoder
     *         checks that the frames decoded after seeking are keyframes. In big
     *         files, from the index of MOV and AVI files, which have all the
     *         frames: those of other formats have only keyframes.
     */
    private boolean hasDoubtfulKeyframes(PacketScan scan) {
        AVCodecDescriptor descriptor = avcodec_descriptor_get(stream.codecpar().codec_id());
        if (descriptor == null || (descriptor.props() & AV_CODEC_PROP_INTRA_ONLY) != 0) {
            return false;
        }
        long keys = 0;
        long total = 0;
        if (!scan.isTailOnly() && !scan.isTimeout()) {
            keys = scan.getKeyframeCount();
            total = scan.getTimedPackets();
        } else {
            String format = input.iformat().name();
            if (!format.startsWith("mov,") && !format.equals("avi")) {
                return false;
            }
            int entries = avformat_index_get_entries_count(stream);
            // Some of them in long videos
            int step = Math.max(1, entries / 10000);
            for (int i = 0; i < entries; i += step) {
                AVIndexEntry entry = avformat_index_get_entry(stream, i);
                if (entry != null) {
                    total++;
                    if ((entry.flags() & AVINDEX_KEYFRAME) != 0) {
                        keys++;
                    }
                }
            }
        }
        return total >= 8 && keys >= 0.9 * total;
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
        skipNonRef = !dense && NONREF_CODECS.contains(parameters.codec_id());
        decoderThreads = threads;
        // Frame threads delay the first frame after seeking until as many are
        // decoded: only in dense decoding (see DENSE_MIN), else slice threads
        frameThreadsAllowed = canFrameThreads(codec);
        frameThreads = dense && frameThreadsAllowed && frameThreadCount > 1;
        AVDictionary options = new AVDictionary();
        if (frameThreads) {
            av_dict_set(options, "threads", String.valueOf(frameThreadCount), 0);
            av_dict_set(options, "thread_type", "frame", 0);
        } else {
            av_dict_set(options, "threads", threads > 0 ? String.valueOf(threads) : "auto", 0);
            av_dict_set(options, "thread_type", "slice", 0);
        }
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
     * Decides, before the decoder is opened, if the decoding is dense (see
     * DENSE_MIN): if many frames are expected to be decoded per thumb, as known
     * from the keyframes or because all are decoded. When the keyframes are not
     * known, this is decided while extracting.
     *
     * @param byKeys
     *            if the frames are extracted by the numbers of the keyframes.
     */
    private void setDense(int numThumbs, int threads, boolean byKeys, Keyframes keyframes) {
        double perThumb = Double.NaN;
        boolean seeks = true;
        if (byPosition || !denseAllowed) {
            return;
        }
        if (byKeys) {
            perThumb = getExpectedFrames(numThumbs, byKeys, keyframes) / numThumbs;
        } else if (totalFrames > 0) {
            // All the frames are decoded from the start, unless they are too big to
            // be kept: then they are taken by the numbers of the packets, which frame
            // threads would give later
            if (4L * numThumbs * outWidth * outHeight * 3 > MAX_KEPT_BYTES) {
                return;
            }
            perThumb = (double) totalFrames / numThumbs;
            seeks = false;
        } else if (!presentationTimes) {
            // By their times: frame threads would give frames without presentation
            // times the decoding times of later packets
            return;
        } else if (noIndex || keyframes != null) {
            perThumb = getExpectedFrames(numThumbs, byKeys, keyframes) / numThumbs;
            seeks = !noIndex;
        }
        if (perThumb >= DENSE_MIN) {
            dense = true;
            frameThreadCount = frameThreadsFor(perThumb, seeks, threads);
            result.range += "+dense";
        }
    }

    /**
     * @return how many frames are expected to be decoded, at most if the keyframes
     *         are not known.
     */
    private double getExpectedFrames(int numThumbs, boolean byKeys, Keyframes keyframes) {
        double fps = info.fps > 0 ? info.fps : 25;
        double sum = 0;
        if (byKeys) {
            // As extractByKeyframes: a keyframe in the slice, else the frames from
            // the keyframe before its center
            for (int i = 0; i < numThumbs; i++) {
                double from = (i == 0 ? 0.25 : i) * totalFrames / numThumbs;
                double center = (i + 0.5) * totalFrames / numThumbs;
                double to = (i + 1.0) * totalFrames / numThumbs;
                int before = keyBefore(center);
                int after = before >= 0 && keyNumbers[before] >= center ? before : before + 1;
                boolean inSlice = (before >= 0 && keyNumbers[before] >= from)
                        || (after < keyNumbers.length && keyNumbers[after] < to);
                sum += inSlice || before < 0 ? 1 : center - keyNumbers[before] + 1;
            }
            return sum;
        }
        double all = totalFrames > 0 ? totalFrames : result.duration * fps;
        if (totalFrames > 0 || noIndex) {
            // Decoded from the start
            return all;
        }
        if (keyframes != null) {
            // As extractFrames, in slices of equal length
            for (int i = 0; i < numThumbs; i++) {
                double from = result.start + (i == 0 ? 0.25 : i) * result.duration / numThumbs;
                double center = result.start + (i + 0.5) * result.duration / numThumbs;
                double to = result.start + (i + 1.0) * result.duration / numThumbs;
                double before = keyframes.before(center);
                boolean inSlice = before >= from - EPSILON || keyframes.after(center) < to - EPSILON;
                sum += inSlice || Double.isNaN(before) ? 1 : (center - before) * fps + 1;
            }
            return sum;
        }
        return Math.min(all, 2 * MAX_CONTINUE * fps * numThumbs);
    }

    /**
     * @return the threads of the decoder: one if the work is small, whatever else is
     *         being done (see ONE_THREAD_PIXELS).
     */
    private int limitThreads(int numThumbs, int threads, boolean byKeys, Keyframes keyframes, PacketScan scan) {
        if (info.format != null && MANY_THREADS_CODECS.contains(info.format)) {
            return threads;
        }
        double frames = getExpectedFrames(numThumbs, byKeys, keyframes);
        if (!scan.isTailOnly() && !scan.isTimeout() && scan.getPackets() > 0) {
            // The frame rate told by a damaged file may be a thousand times the right one
            frames = Math.min(frames, scan.getPackets());
        }
        return limitThreads(frames, info.width, info.height, threads);
    }

    static int limitThreads(double frames, int width, int height, int threads) {
        return frames * width * height <= ONE_THREAD_PIXELS ? 1 : threads;
    }

    /**
     * @return the threads given to the decoder in the last extraction.
     */
    int getDecoderThreads() {
        return decoderThreads;
    }

    /**
     * @param perThumb
     *            frames decoded per thumb, on average.
     * @param seeks
     *            if the decoder seeks for each thumb. Each seek drops as many
     *            frames as threads: then they are at most about half the frames
     *            decoded per thumb.
     * @param threads
     *            given for the decoder, 0 or less for as many as the processors.
     * @return the frame threads for a dense decoding, frame threads if more than
     *         one.
     */
    private int frameThreadsFor(double perThumb, boolean seeks, int threads) {
        int available = Math.min(16, threads > 0 ? threads : Runtime.getRuntime().availableProcessors());
        // Each one decodes a whole picture, which a small file may have of any size
        long picture = 4L * Math.max(1, info.width) * Math.max(1, info.height);
        available = (int) Math.min(available, Math.max(1, MAX_THREADS_BYTES / picture));
        return seeks ? Math.min(available, 1 + (int) (perThumb / 2)) : available;
    }

    /**
     * @return if the decoder can have frame threads: without them, the decoding is
     *         not dense (see DENSE_MIN), as not skipping frames would just be
     *         slower.
     */
    private boolean canFrameThreads(AVCodec codec) {
        return !lastTry && codec != null && (codec.capabilities() & AV_CODEC_CAP_FRAME_THREADS) != 0;
    }

    /**
     * @return if the video is HEVC with wavefronts (see HevcParameterSets): then
     *         slice threads decode each frame in parallel, without the cost of
     *         frame threads at each seek, and the decoding is not dense.
     */
    private boolean hasWavefronts() {
        AVCodecParameters parameters = stream.codecpar();
        int size = parameters.extradata_size();
        if (parameters.codec_id() != AV_CODEC_ID_HEVC || parameters.extradata() == null || size <= 0) {
            return false;
        }
        byte[] extradata = bytes(parameters.extradata(), size);
        return Boolean.TRUE.equals(HevcParameterSets.hasWavefronts(extradata));
    }

    /**
     * Applies a dense decoding decided while extracting: no frame skipped, and a
     * new decoder if it has frame threads, as the threads of a decoder cannot
     * change once it is open. Called before seeking or rewinding, which reset the
     * decoder anyway.
     */
    private void applyDense() throws IOException {
        densePending = false;
        if (!dense) {
            return;
        }
        skipNonRef = false;
        if (frameThreadsAllowed && frameThreadCount > 1 && !frameThreads) {
            avcodec_free_context(decoder);
            openDecoder(decoderThreads);
        }
    }

    /**
     * Before decoding all the frames from the start, in the slices left: dense if
     * they are many per thumb.
     */
    private void prepareSequential(int numThumbs) throws IOException {
        if (!dense && denseAllowed && presentationTimes) {
            double perThumb = result.duration * (info.fps > 0 ? info.fps : 25) / numThumbs;
            if (perThumb >= DENSE_MIN) {
                dense = true;
                frameThreadCount = frameThreadsFor(perThumb, false, decoderThreads);
                result.range += "+dense";
            }
        }
        applyDense();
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
    private void extractFrames(int numThumbs, Keyframes keyframes, PacketScan scan, FrameSink frameSink)
            throws IOException {
        validateKeys = hasDoubtfulKeyframes(scan);
        double end = result.start + result.duration;
        // Frames last at least this when their duration is not known
        double minDuration = info.fps > 0 ? 1 / info.fps : 0;
        // The gaps are known if the time range is that of the packets
        Timeline.Gaps gaps = null;
        if (!Double.isNaN(packetStart)) {
            gaps = scan.hasTimes() || !canSeekBytes() ? scan::getGaps : new SeekedGaps(result.start, end);
        }
        Timeline timeline = new Timeline(result.start, end, gaps, minDuration, numThumbs);
        if (gaps instanceof SeekedGaps && !((SeekedGaps) gaps).close()) {
            result.timeout = FFmpegLibs.isExpired(deadline);
            return;
        }
        if (timeline.hasGaps()) {
            result.range += "+gaps";
        }
        this.keyframes = keyframes;
        firstKeyframe = keyframes == null ? Double.NaN : keyframes.after(Double.NEGATIVE_INFINITY);
        imprecise = !isIndexed() && (input.iformat().flags() & AVFMT_GENERIC_INDEX) == 0;
        // Frames this close are decoded rather than seeked to: seeking costs
        // the frames dropped after it, e.g. B-frames that refer to earlier ones
        double near = info.fps > 0 ? 4 / info.fps : 0.2;
        // Seeking may not work in broken files: then the video is decoded from the
        // start, without seeking
        boolean sequential = false;
        if (noIndex) {
            // Without its index, an AVI file does not tell which frames are
            // keyframes: seeking would start decoding anywhere
            if (!rewind()) {
                return;
            }
            sequential = true;
        }
        // If the slices were made again from the first frame decoded
        boolean restarted = false;
        long begin = System.nanoTime();
        for (int i = 0; i < numThumbs; i++) {
            if (FFmpegLibs.mustStop(deadline)) {
                result.timeout = FFmpegLibs.isExpired(deadline);
                return;
            }
            // The slice of the video and its center, in the time range without
            // its gaps
            double from = timeline.getTime((double) i / numThumbs);
            double center = timeline.getTime((i + 0.5) / numThumbs);
            double to = timeline.getTime((i + 1.0) / numThumbs);
            if (i == 0) {
                // Not the very first frame, which is often black
                from = timeline.getTime(0.25 / numThumbs);
            }

            // A dense decoding decided while extracting starts with a seek, whatever
            // the threads: the same thumbs with any number of them
            boolean canContinue = !densePending && positioned && !endOfDecoder && lastTime < center - EPSILON;
            // If it is, this slice gets just a keyframe that it has, if any
            boolean late = isLate(begin, i, numThumbs);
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
                        seekTo = keyframes.seekTime(inSlice);
                    }
                } else if (!canContinue || (!Double.isNaN(before) && before > lastTime + near)) {
                    // Seeking goes to a keyframe after the current position. If it may go
                    // to any packet, that keyframe is the one asked for: decoding would
                    // start at the one after the center
                    seekTo = imprecise && !Double.isNaN(before) ? before : center;
                }
            } else if (!canContinue || center - lastTime > Math.max(MAX_CONTINUE, late ? 0 : gop)) {
                // Before the center, to find a keyframe in the slice: seeking may go
                // to any packet, decoding starts at the next keyframe
                double distance = getSeekDistance(from, center, to);
                seekTo = center - (late ? Math.min(distance, center - from) : distance);
            }

            int decoded = result.decoded;
            int seeks = result.seeks;
            if (FFmpegLibs.isVerbose()) {
                System.err.println(String.format(Locale.ROOT,
                        "FFmpeg slice %d of %s: %.3f-%.3f, center %.3f, last %.3f, %s", i, name, from, to, center,
                        lastTime, Double.isNaN(seekTo) ? "goes on" : String.format("seeks to %.3f", seekTo)));
            }
            if (!Double.isNaN(seekTo) && densePending) {
                applyDense();
            }
            if (!Double.isNaN(seekTo) && !seek(seekTo)) {
                // Where reading goes on is not known: seeking without an index
                // reads packets, also when it fails. Again from the start,
                // decoding all.
                prepareSequential(numThumbs);
                if (!rewind()) {
                    return;
                }
                sequential = true;
                result.range += "+sequential";
            }
            canGoBack = keyframes == null && imprecise && !sequential && !late && !Double.isNaN(seekTo);
            decoded = result.decoded;
            AVFrame thumb = decodeFrame(from, center, to);
            while (canGoBack && isAfterSlice(from, to, thumb, decoded)) {
                // The keyframes are further apart than it went back, now and in the next
                // slices: at least twice as far
                double known = gop;
                gop = Math.max(gop, (pending ? lastTime : to) - seekTo);
                seekTo = center - Math.max(2 * (center - seekTo), getSeekDistance(from, center, to));
                if (!seek(seekTo)) {
                    badSeek = true;
                    break;
                }
                decoded = result.decoded;
                thumb = decodeFrame(from, center, to);
                if (isInGap(from, to)) {
                    // It was not that
                    gop = known;
                }
            }
            canGoBack = false;
            if (thumb == null && pending && fromStart && !restarted && result.frames == 0 && lastTime > to
                    && lastTime < end) {
                // Nothing before this frame could be decoded, e.g. frames that
                // refer to a keyframe that was cut off: the slices start at it
                timeline = new Timeline(lastTime, end, gaps, minDuration, numThumbs);
                restarted = true;
                result.range += "+restart";
                i = -1;
                continue;
            }
            if (badSeek && !sequential) {
                // Again from the start, decoding all
                prepareSequential(numThumbs);
                if (!rewind()) {
                    return;
                }
                sequential = true;
                result.range += badKeys ? "+badkeys+sequential" : "+sequential";
                thumb = decodeFrame(from, center, to);
            } else if (thumb == null && !sequential && result.seeks > seeks && result.decoded == decoded && endOfDecoder
                    && !result.timeout) {
                // Nothing at all after seeking: again from the start, decoding all
                prepareSequential(numThumbs);
                if (!rewind()) {
                    return;
                }
                sequential = true;
                result.range += "+sequential";
                thumb = decodeFrame(from, center, to);
            }
            if (thumb != null && thumbFirst) {
                writeUnlessBlack(thumb, to, frameSink);
            } else if (thumb != null) {
                writeFrameSafely(thumb, frameSink);
            }
            if (endOfFile && endOfDecoder) {
                // Nothing is shown after the last frame
                return;
            }
            if (keyframes == null && !dense && denseAllowed && presentationTimes && !sequential && numThumbs - i > 2) {
                // How many frames a thumb takes, known only now when the keyframes
                // are not: dense from the next slice, if many
                double perThumb = (double) result.decoded / (i + 1);
                if (perThumb >= DENSE_MIN) {
                    dense = true;
                    densePending = true;
                    frameThreadCount = frameThreadsFor(perThumb, true, decoderThreads);
                    result.range += "+dense";
                }
            }
        }
    }

    /**
     * @return if there would be no time for the thumbs left, at the pace of those
     *         done, e.g. because all the frames of a big video are being decoded.
     */
    private boolean isLate(long begin, int done, int numThumbs) {
        double elapsed = System.nanoTime() - begin;
        double time = deadline - begin;
        return done > 0 && elapsed > 0.1 * time && elapsed / done * numThumbs > 0.8 * time;
    }

    /**
     * @return how long before the center of a slice to seek to, in seconds, when it
     *         is not known where the keyframes are: as far as they are apart, if that
     *         is known, but not before a slice that must have one.
     */
    private double getSeekDistance(double from, double center, double to) {
        double distance = Math.min(MAX_CONTINUE, (to - from) / 2);
        if (gop <= distance) {
            return distance;
        }
        return gop <= to - from ? Math.min(gop, center - from) : gop;
    }

    /**
     * @param thumb
     *            what {@link #decodeFrame} gave for a slice after seeking.
     * @param decoded
     *            the frames decoded before it.
     * @return if decoding started after the slice, or could not start, but the slice
     *         has frames: there is no keyframe between the position seeked to and its
     *         end.
     */
    private boolean isAfterSlice(double from, double to, AVFrame thumb, int decoded) {
        if (thumb != null || fromStart || isInGap(from, to) || FFmpegLibs.mustStop(deadline)) {
            return false;
        }
        return noKey || (pending && result.decoded == decoded + 1) || (endOfDecoder && result.decoded == decoded);
    }

    /**
     * @return if the packets read since the last seek tell that there is nothing in
     *         a slice, e.g. between two recordings of the same file.
     */
    private boolean isInGap(double from, double to) {
        return gapStart < from && gapEnd > to;
    }

    /**
     * Gives a frame decoded first after seeking to the sink, unless it is black, as
     * the first frames of a VC-1 image slideshow, whose decoder clears the picture
     * it had when seeking: then the frame decoded BLACK_SKIP later, or the last one
     * of the slice before it, if it is not black.
     *
     * @param to
     *            end of the slice, in seconds.
     */
    private void writeUnlessBlack(AVFrame thumb, double to, FrameSink frameSink) throws IOException {
        double time = thumb.pts() * timeBase;
        String keyframe = (thumb.flags() & AV_FRAME_FLAG_KEY) != 0 ? ", keyframe" : "";
        try {
            if (!filter(thumb)) {
                return;
            }
        } catch (IOException e) {
            countError(e);
            return;
        } finally {
            av_frame_unref(thumb);
        }
        if (!isBlack(filtered.plane(0, outHeight))) {
            writeFiltered(filtered, time, keyframe, frameSink);
            return;
        }
        if (blackThumb == null && (blackThumb = av_frame_alloc()) == null) {
            writeFiltered(filtered, time, keyframe + ", black", frameSink);
            return;
        }
        av_frame_move_ref(blackThumb, filtered);
        try {
            // The last frame decoded, kept in candidate, unused here
            double kept = Double.NaN;
            // A frame already decoded, after the black one, comes first
            while (pending || receiveFrame(Double.NEGATIVE_INFINITY)) {
                pending = false;
                double next = lastTime;
                if (next >= to - EPSILON) {
                    // A frame of a next slice
                    pending = true;
                    break;
                }
                av_frame_unref(candidate);
                av_frame_move_ref(candidate, frame);
                kept = next;
                if (next - time >= BLACK_SKIP) {
                    break;
                }
            }
            if (kept > time + EPSILON) {
                try {
                    if (filter(candidate)) {
                        if (!isBlack(filtered.plane(0, outHeight))) {
                            writeFiltered(filtered, kept, ", after black", frameSink);
                            return;
                        }
                        av_frame_unref(filtered);
                    }
                } catch (IOException e) {
                    countError(e);
                } finally {
                    av_frame_unref(candidate);
                }
            }
            // None better
            writeFiltered(blackThumb, time, keyframe + ", black", frameSink);
        } finally {
            av_frame_unref(blackThumb);
            av_frame_unref(candidate);
        }
    }

    /**
     * @return true if all the pixels of a packed BGR frame are about black,
     *         sampling some of them.
     */
    private boolean isBlack(Plane pixels) {
        int stepX = Math.max(1, outWidth / 64);
        int stepY = Math.max(1, outHeight / 64);
        byte[] row = new byte[outWidth * 3];
        for (int y = 0; y < outHeight; y += stepY) {
            pixels.getRow(y, row, 0, row.length);
            for (int x = 0; x < outWidth * 3; x += 3 * stepX) {
                if ((row[x] & 0xff) > MAX_BLACK || (row[x + 1] & 0xff) > MAX_BLACK || (row[x + 2] & 0xff) > MAX_BLACK) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Extracts frames by their numbers from a video in which nothing was found,
     * opened again without discarding anything.
     */
    private void extractLastTry(int numThumbs, FrameSink frameSink, int threads) throws IOException {
        lastTry = true;
        if (!reopen()) {
            result.timeout = FFmpegLibs.isExpired(deadline);
            return;
        }
        // Without reduced resolution (some videos, e.g. lossless JPEG, are decoded
        // only at full size) and showing all the frames
        avcodec_free_context(decoder);
        decoder = null;
        PacketScan scan = scan(false);
        if (scan.isTimeout() || scan.getPackets() == 0) {
            result.timeout = FFmpegLibs.isExpired(deadline);
            return;
        }
        totalFrames = scan.getPackets();
        openDecoder(limitThreads(numThumbs, threads, false, null, scan));
        result.range += "+lasttry";
        extractByNumber(numThumbs, 0, frameSink);
    }

    /**
     * Extracts the frames at the centers of equal slices of the video, by their
     * numbers: decodes all from the start. How many frames there are is known only
     * at the end: a frame may have two packets, one per field, decoders drop broken
     * frames, and frames come out of the decoder later than their packets go in.
     * Until then, frames at regular intervals are kept, scaled, at most four times
     * as many as the thumbs.
     *
     * @param firstSlice
     *            the first slice whose frame is extracted: those of the slices
     *            before it already were.
     */
    private void extractByNumber(int numThumbs, int firstSlice, FrameSink frameSink) throws IOException {
        if (!rewind()) {
            return;
        }
        if (4L * numThumbs * outWidth * outHeight * 3 > MAX_KEPT_BYTES) {
            // Too many or too big to be kept. By the numbers of the packets, which
            // frame threads would give later.
            if (frameThreads) {
                frameThreadCount = 0;
                avcodec_free_context(decoder);
                openDecoder(decoderThreads);
            }
            extractByPacketNumber(numThumbs, firstSlice, frameSink);
            return;
        }
        List<AVFrame> kept = new ArrayList<>();
        List<Long> numbers = new ArrayList<>();
        try {
            long step = 1;
            long count = 0;
            while (receiveFrame(Double.NEGATIVE_INFINITY)) {
                long number = count++;
                try {
                    if (number % step == 0 && filter(frame)) {
                        AVFrame thumb = av_frame_alloc();
                        if (thumb == null) {
                            av_frame_unref(filtered);
                            throw new IOException("Out of memory");
                        }
                        av_frame_move_ref(thumb, filtered);
                        kept.add(thumb);
                        numbers.add(number);
                    }
                } catch (IOException e) {
                    countError(e);
                } finally {
                    av_frame_unref(frame);
                }
                if (kept.size() > 4 * numThumbs) {
                    step *= 2;
                    for (int k = kept.size() - 1; k >= 0; k--) {
                        if (numbers.get(k) % step != 0) {
                            av_frame_free(kept.remove(k));
                            numbers.remove(k);
                        }
                    }
                }
            }
            // For each slice, the frame kept nearest to its center, not after it
            // nor taken already
            int k = 0;
            for (int i = firstSlice; i < numThumbs && k < kept.size(); i++) {
                double center = (i + 0.5) * count / numThumbs;
                double to = (i + 1.0) * count / numThumbs;
                if (numbers.get(k) >= to) {
                    continue;
                }
                while (k + 1 < kept.size() && numbers.get(k + 1) < to
                        && Math.abs(numbers.get(k + 1) - center) <= Math.abs(numbers.get(k) - center)) {
                    k++;
                }
                writeFiltered(kept.get(k), Double.NEGATIVE_INFINITY, ", number " + numbers.get(k), frameSink);
                k++;
            }
        } finally {
            for (AVFrame thumb : kept) {
                av_frame_free(thumb);
            }
        }
    }

    /**
     * Extracts the frames by the numbers of the packets sent to the decoder, which
     * may give them later or drop some, without keeping frames.
     */
    private void extractByPacketNumber(int numThumbs, int firstSlice, FrameSink frameSink) throws IOException {
        // By the packets sent to the decoder: a frame may have two, one per field
        long taken = -1;
        for (int i = firstSlice; i < numThumbs; i++) {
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
     * Extracts the frames at the centers of equal slices of a raw stream by their
     * numbers, as {@link #extractFrames} does by their times: a keyframe inside a
     * slice is taken instead of the frame at its center, and the decoder seeks to
     * the position of the keyframe before a frame, unless it is near. The packets
     * sent to the decoder get the numbers the scan counted, from the key packet
     * seeked to, found by its position, and the frames get those of their packets.
     * If a frame has none, all the frames are decoded from the start.
     */
    private void extractByKeyframes(int numThumbs, FrameSink frameSink) throws IOException {
        numbered = true;
        result.range += "+keys";
        try {
            boolean sequential = false;
            // Number of the first packet sent since the decoder was reset
            long firstNumber = 0;
            for (int i = 0; i < numThumbs; i++) {
                if (FFmpegLibs.mustStop(deadline)) {
                    result.timeout = FFmpegLibs.isExpired(deadline);
                    return;
                }
                // The slice, in frames: not the very first frame, which is often
                // black
                double from = (i == 0 ? 0.25 : i) * totalFrames / numThumbs;
                double center = (i + 0.5) * totalFrames / numThumbs;
                double to = (i + 1.0) * totalFrames / numThumbs;

                boolean canContinue = positioned && !endOfDecoder && nextNumber >= 0 && frameNumber < center;
                int seekTo = -1;
                if (sequential) {
                    if (!positioned) {
                        // Nothing more after the end
                        return;
                    }
                } else if (!pending) {
                    int before = keyBefore(center);
                    int after = before >= 0 && keyNumbers[before] >= center ? before : before + 1;
                    boolean beforeInSlice = before >= 0 && keyNumbers[before] >= from;
                    boolean afterInSlice = after < keyNumbers.length && keyNumbers[after] < to;
                    int inSlice = -1;
                    if (beforeInSlice && (!afterInSlice || center - keyNumbers[before] <= keyNumbers[after] - center)) {
                        inSlice = before;
                    } else if (afterInSlice) {
                        inSlice = after;
                    }
                    if (inSlice >= 0) {
                        // Decodes just that keyframe, unless the decoder is already
                        // past it or near it
                        if (!canContinue || keyNumbers[inSlice] > nextNumber + NEAR_FRAMES) {
                            seekTo = inSlice;
                        }
                    } else if (!canContinue || (before >= 0 && keyNumbers[before] > nextNumber + NEAR_FRAMES)) {
                        // The keyframe before the center, or the first one
                        seekTo = Math.max(before, 0);
                    }
                }
                if (FFmpegLibs.isVerbose()) {
                    System.err.println(String.format(Locale.ROOT,
                            "FFmpeg slice %d of %s: frames %.1f-%.1f, center %.1f, next %d, %s", i, name, from, to,
                            center, nextNumber, seekTo < 0 ? "goes on" : "seeks to " + keyNumbers[seekTo]));
                }
                if (seekTo >= 0) {
                    if (seekToKey(seekTo)) {
                        firstNumber = keyNumbers[seekTo];
                    } else {
                        // Again from the start, decoding all
                        if (!rewind()) {
                            return;
                        }
                        seekNumber = -1;
                        firstNumber = keyNumbers[0];
                        sequential = true;
                        result.range += "+sequential";
                    }
                }
                if (!pending) {
                    // The frames that others do not need are skipped until near
                    // the center
                    skipBeforePacket = (long) center - 2L * Math.max(1, decoder.has_b_frames() + 1) - firstNumber;
                }

                AVFrame thumb = decodeNumbered(from, center, to);
                if (numberLost) {
                    // The packets are not where the scan found them: all the
                    // frames are decoded from the start, for the slices left
                    numbered = false;
                    result.range += "+unnumbered";
                    extractByNumber(numThumbs, i, frameSink);
                    return;
                }
                if (thumb != null) {
                    writeNumbered(thumb, frameSink);
                }
                if (endOfFile && endOfDecoder) {
                    // Nothing is shown after the last frame
                    return;
                }
                if (lateKeys && !sequential) {
                    // Seeking would leave slices without frames: decoding goes on
                    // from here, without seeking
                    sequential = true;
                    result.range += "+sequential";
                }
            }
        } finally {
            numbered = false;
        }
    }

    /**
     * Seeks to a key packet of a raw stream, by its position in the file.
     *
     * @param key
     *            index of the packet in {@link #keyNumbers}.
     */
    private boolean seekToKey(int key) {
        result.seeks++;
        if (!seekToPosition(keyPositions[key])) {
            return false;
        }
        resetDecoder(0);
        fromStart = false;
        seekNumber = keyNumbers[key];
        return true;
    }

    /**
     * @return the index in {@link #keyNumbers} of the last key packet whose number
     *         is not after a number, or -1 if there is none.
     */
    private int keyBefore(double number) {
        int i = Arrays.binarySearch(keyNumbers, (long) Math.floor(number));
        return i >= 0 ? i : -i - 2;
    }

    /**
     * @return true if a frame decoded from a raw stream is a keyframe, which not
     *         all decoders flag: the scan found a key packet with its number.
     */
    private boolean isKeyframe(AVFrame frame, long number) {
        return (frame.flags() & AV_FRAME_FLAG_KEY) != 0 || Arrays.binarySearch(keyNumbers, number) >= 0;
    }

    /**
     * Decodes until the frame of a slice, by the numbers of the frames, as
     * {@link #decodeFrame} does by their times: a keyframe in it, up to its center,
     * or the frame shown at its center. If none was decoded before the center since
     * seeking, the first one after it in the slice.
     *
     * @return the frame, {@link #frame} or {@link #candidate}, whose number is put
     *         in {@link #thumbNumber}, or null if there is none in time or a frame
     *         has no number.
     */
    private AVFrame decodeNumbered(double from, double center, double to) throws IOException {
        boolean hasCandidate = false;
        long candidateNumber = -1;
        while (true) {
            if (!pending && !receiveFrame(Double.NEGATIVE_INFINITY)) {
                // End of the video, deadline or error
                thumbNumber = candidateNumber;
                return hasCandidate ? candidate : null;
            }
            // The first frame after seeking is where decoding starts, as a
            // keyframe
            boolean first = firstAfterSeek && !pending;
            firstAfterSeek = false;
            pending = false;
            long number = frameNumber;
            if (number < 0) {
                av_frame_unref(frame);
                if (hasCandidate) {
                    av_frame_unref(candidate);
                }
                numberLost = true;
                return null;
            }
            if (first && seekNumber >= 0 && number > seekNumber + NEAR_FRAMES) {
                lateKeys = true;
            }
            if (number <= lastWrittenNumber) {
                // Already extracted, or before it
                av_frame_unref(frame);
                continue;
            }
            if (number <= center) {
                // A frame lasts until the next number
                if ((number >= from && (first || isKeyframe(frame, number))) || number + 1 > center) {
                    if (hasCandidate) {
                        av_frame_unref(candidate);
                    }
                    thumbNumber = number;
                    return frame;
                }
                // Shown at the center if the next one is after it
                av_frame_unref(candidate);
                av_frame_move_ref(candidate, frame);
                candidateNumber = number;
                hasCandidate = true;
                continue;
            }
            if (hasCandidate) {
                // This one may be the frame of a next slice
                pending = true;
                thumbNumber = candidateNumber;
                return candidate;
            }
            if (number < to) {
                thumbNumber = number;
                return frame;
            }
            pending = true;
            return null;
        }
    }

    /**
     * Gives a frame taken by its number, {@link #thumbNumber}, through the filters
     * to the sink, and frees it.
     */
    private void writeNumbered(AVFrame thumb, FrameSink frameSink) {
        long number = thumbNumber;
        lastWrittenNumber = number;
        try {
            String keyframe = isKeyframe(thumb, number) ? ", keyframe" : "";
            if (filter(thumb)) {
                writeFiltered(filtered, Double.NEGATIVE_INFINITY, ", number " + number + keyframe, frameSink);
            }
        } catch (IOException e) {
            countError(e);
        } finally {
            av_frame_unref(thumb);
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
            if (!seekToPosition(position)) {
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

    /**
     * @param position
     *            in the file, for the formats that can seek to any.
     */
    private boolean seekToPosition(long position) {
        return avformat_seek_file(input, -1, Long.MIN_VALUE, position, Long.MAX_VALUE, AVSEEK_FLAG_BYTE) >= 0;
    }

    private boolean seek(double time) {
        if (imprecise) {
            time -= SEEK_MARGIN;
        }
        if (time <= result.start + EPSILON || time < 0
                || (!Double.isNaN(firstKeyframe) && !(keyframes.before(time) > firstKeyframe + EPSILON))) {
            // The start: some demuxers do not seek to negative times (MKV), or
            // give other timestamps after seeking (AVI with a broken index)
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
        // Formats without an index of their own seek to the keyframe before the
        // time asked, which the scan found. Some give the frames after it other
        // timestamps (TMV starts them again).
        seekKey = imprecise || isIndexed() || keyframes == null ? Double.NaN : keyframes.before(time);
        fromStart = false;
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
        fromStart = true;
        if (badKeys) {
            // The flags of the packets do not tell where the keyframes are: the
            // first packets are not skipped, e.g. palettes sent as packets
            waitKey = false;
            firstAfterSeek = false;
        }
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
        seekKey = Double.NaN;
        badSeek = false;
        if (pending) {
            av_frame_unref(frame);
            pending = false;
        }
        av_frame_unref(candidate);
        positioned = true;
        endOfInput = false;
        endOfFile = false;
        readErrors = 0;
        endOfDecoder = false;
        lastTime = Double.NEGATIVE_INFINITY;
        lastPts = AV_NOPTS_VALUE;
        seekTime = time;
        waitKey = !lastTry;
        noKey = false;
        packetTime = Double.NaN;
        gapStart = 0;
        gapEnd = 0;
        firstAfterSeek = waitKey;
        // The keyframes seen before seeking say nothing about the interval
        lastKeyTime = Double.NaN;
        skipped = 0;
        sentPackets = 0;
        skipBeforePacket = 0;
        nextNumber = -1;
        frameNumber = -1;
        needPalette = true;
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
        boolean candidateFirst = false;
        while (true) {
            if (!pending && !receiveFrame(center)) {
                // End of the video, deadline or error
                thumbFirst = candidateFirst;
                return hasCandidate ? candidate : null;
            }
            boolean first = firstAfterSeek && !pending;
            firstAfterSeek = false;
            pending = false;
            double time = lastTime;
            // A keyframe of the file that the decoder does not take as one: its
            // frame would be broken
            boolean notKey = first && validateKeys && !fromStart && (frame.flags() & AV_FRAME_FLAG_KEY) == 0;
            if (notKey || (first && (time > seekTarget + seekTolerance()
                    || time < seekKey - Math.max(0.1, info.fps > 0 ? 4 / info.fps : 0)))) {
                // Seeking went after the time asked (seen in ASF, MKV), or the
                // frame is before the keyframe seeked to
                av_frame_unref(frame);
                badSeek = true;
                badKeys |= notKey;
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
                    thumbFirst = first;
                    return frame;
                }
                // Shown at the center if the next one is after it
                av_frame_unref(candidate);
                av_frame_move_ref(candidate, frame);
                hasCandidate = true;
                candidateFirst = first;
                continue;
            }
            if (hasCandidate) {
                // This one may be the frame of a next slice
                pending = true;
                thumbFirst = candidateFirst;
                return candidate;
            }
            // Or the keyframe seeked to, whose time may be in decoding order (AVI)
            if (time < limit || (first && time <= seekTarget + seekTolerance())) {
                thumbFirst = first;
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
                if (numbered && frame.pts() != AV_NOPTS_VALUE) {
                    // The number of its packet, which the decoder gives the frame.
                    // The frames come in the order they are shown, which differs
                    // from that of their packets: those that come after a frame
                    // get higher numbers, at most a few frames away from those of
                    // their packets.
                    frameNumber = frameNumber < 0 ? frame.pts() : Math.max(frame.pts(), frameNumber + 1);
                } else {
                    frameNumber = -1;
                }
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
                if (++readErrors <= MAX_READ_ERRORS && !FFmpegLibs.isEnd(input, ret)) {
                    // A damaged part: there may be packets after it
                    continue;
                }
                // The frames still in the decoder are taken
                endOfInput = true;
                endOfFile = ret == AVERROR_EOF;
                avcodec_send_packet(decoder, null);
                continue;
            }
            readErrors = 0;
            if (packet.stream_index() != streamIndex || packet.size() == 0) {
                // An empty packet would tell the decoder that the input ended
                av_packet_unref(packet);
                continue;
            }
            keepPalette();
            long ts = packet.pts() != AV_NOPTS_VALUE ? packet.pts() : packet.dts();
            if (ts != AV_NOPTS_VALUE && !(ts * timeBase <= packetTime)) {
                if (ts * timeBase - packetTime > gapEnd - gapStart) {
                    gapStart = packetTime;
                    gapEnd = ts * timeBase;
                }
                packetTime = ts * timeBase;
            }
            if (waitKey) {
                if ((packet.flags() & AV_PKT_FLAG_KEY) == 0) {
                    if (skipped++ < MAX_WAIT_KEY) {
                        av_packet_unref(packet);
                        continue;
                    }
                    if (canGoBack && !fromStart) {
                        av_packet_unref(packet);
                        noKey = true;
                        return false;
                    }
                    firstAfterSeek = false;
                }
                waitKey = false;
                keyPosition = packet.pos();
                if (numbered) {
                    // Numbered from the key packet the scan found at its position
                    int key = Arrays.binarySearch(keyPositions, keyPosition);
                    nextNumber = key >= 0 ? keyNumbers[key] : -1;
                }
            }
            // Frames long before the one wanted are decoded only if others need
            // them. Not the first one, the keyframe decoding starts at.
            boolean early = skipNonRef && ((ts != AV_NOPTS_VALUE && ts * timeBase < wanted - SKIP_NONREF)
                    || (sentPackets > 0 && sentPackets < skipBeforePacket));
            decoder.skip_frame(early ? AVDISCARD_NONREF : AVDISCARD_DEFAULT);
            sentPackets++;
            if (numbered) {
                // In place of timestamps, which do not tell where the frames are
                packet.pts(nextNumber >= 0 ? nextNumber++ : AV_NOPTS_VALUE);
                packet.dts(AV_NOPTS_VALUE);
            }
            if (needPalette) {
                attachPalette();
            }
            // Errors are like corrupt packets: skipped
            avcodec_send_packet(decoder, packet);
            av_packet_unref(packet);
        }
    }

    /**
     * Keeps the palette that the packet read has, if any.
     */
    private void keepPalette() {
        if (packet.side_data_elems() <= 0) {
            return;
        }
        if (sideDataSize == null) {
            sideDataSize = arena.allocate(JAVA_LONG);
        }
        MemorySegment data = av_packet_get_side_data(packet, AV_PKT_DATA_PALETTE, sideDataSize);
        if (data == null || sideDataSize.get(JAVA_LONG, 0) < AVPALETTE_SIZE) {
            return;
        }
        long position = packet.pos();
        for (Palette palette : palettes) {
            if (palette.position == position) {
                return;
            }
        }
        if (palettes.size() < MAX_PALETTES) {
            palettes.add(new Palette(position, bytes(data, AVPALETTE_SIZE)));
        }
    }

    /**
     * Gives the first packet sent to the decoder after seeking the palette of its
     * position, the last one before it, if it has none: without one, the decoder
     * makes black frames.
     */
    private void attachPalette() {
        needPalette = false;
        if (palettes.isEmpty()) {
            return;
        }
        if (packet.side_data_elems() > 0) {
            if (av_packet_get_side_data(packet, AV_PKT_DATA_PALETTE, null) != null) {
                return;
            }
        }
        long position = packet.pos();
        Palette chosen = null;
        for (Palette palette : palettes) {
            if (palette.position <= position && (chosen == null || palette.position > chosen.position)) {
                chosen = palette;
            }
        }
        if (chosen == null) {
            chosen = palettes.get(0);
        }
        MemorySegment data = av_packet_new_side_data(packet, AV_PKT_DATA_PALETTE, AVPALETTE_SIZE);
        if (data != null) {
            putBytes(data, chosen.colors);
        }
    }

    /**
     * Gives the decoded frame its timestamp, in {@link #lastTime}.
     */
    private void setFrameTime() {
        frame.time_base(stream.time_base());
        long pts = frame.best_effort_timestamp();
        if (pts != AV_NOPTS_VALUE && !Double.isNaN(packetStart)) {
            double tolerance = Math.max(1, info.fps > 0 ? 10 / info.fps : 0);
            if (pts * timeBase < packetStart - tolerance || pts * timeBase > packetEnd + tolerance) {
                // Far outside the time range of the packets: a wrong timestamp,
                // e.g. in a damaged file. It would hold the frames after it.
                pts = AV_NOPTS_VALUE;
            }
        }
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
            countError(e);
        }
    }

    /**
     * Counts a frame the filters do not take, e.g. from a broken video: the next
     * ones may be fine.
     */
    private void countError(IOException e) {
        result.errors++;
        if (result.error == null) {
            result.error = e.getMessage();
        }
    }

    private void writeFrame(AVFrame frame, FrameSink frameSink) throws IOException {
        try {
            double time = frame.pts() * timeBase;
            boolean keyframe = (frame.flags() & AV_FRAME_FLAG_KEY) != 0;
            if (filter(frame)) {
                writeFiltered(filtered, time, keyframe ? ", keyframe" : "", frameSink);
            }
        } finally {
            av_frame_unref(frame);
        }
    }

    /**
     * Gives a frame that went through the filters to the sink, and frees it.
     *
     * @param time
     *            of the frame, in seconds, for the frames not to be extracted
     *            twice.
     * @param description
     *            of the frame, for the log.
     */
    private void writeFiltered(AVFrame thumb, double time, String description, FrameSink frameSink) {
        try {
            frameSink.frame(outWidth, outHeight, thumb.plane(0, outHeight));
            result.frames++;
            lastWritten = Math.max(lastWritten, time);
            if (FFmpegLibs.isVerbose()) {
                System.err.println(String.format(Locale.ROOT, "FFmpeg frame %d of %s at %s%s", result.frames, name,
                        Double.isFinite(time) ? String.format(Locale.ROOT, "%.3f s", time) : "?", description));
            }
        } finally {
            av_frame_unref(thumb);
        }
    }

    /**
     * Sends a decoded frame through the filters, which rotate and scale it. The
     * frame is not freed.
     *
     * @return true if the result is in {@link #filtered}, false if there is none,
     *         e.g. a frame of only a color in the last try.
     */
    private boolean filter(AVFrame frame) throws IOException {
        if (sampleAspectRatio.num() != 0) {
            frame.sample_aspect_ratio(sampleAspectRatio);
        }
        int[] frameMatrix = prepareFrame(frame);
        if (graph == null || format != frame.format() || frameWidth != frame.width() || frameHeight != frame.height()
                || colorSpace != frame.colorspace() || colorRange != frame.color_range()
                || alphaMode != frame.alpha_mode() || hasMatrix != (frameMatrix != null)
                || (hasMatrix && !Arrays.equals(matrix, frameMatrix))) {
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
        check(av_buffersrc_add_frame_flags(source, frame, AV_BUFFERSRC_FLAG_PUSH | AV_BUFFERSRC_FLAG_NO_CHECK_FORMAT));

        int ret = av_buffersink_get_frame_flags(sink, filtered, AV_BUFFERSINK_FLAG_NO_REQUEST);
        if (ret == AVERROR_EAGAIN || ret == AVERROR_EOF) {
            return false;
        }
        check(ret);
        boolean ok = false;
        try {
            if (filtered.format() != AV_PIX_FMT_BGR24 || filtered.width() != outWidth
                    || filtered.height() != outHeight) {
                throw new IOException("Unexpected frame " + filtered.width() + "x" + filtered.height());
            }
            // Only a color: what decoders give for frames they could not
            // decode, e.g. encrypted
            ok = !lastTry || !isFlat(filtered.plane(0, outHeight));
            return ok;
        } finally {
            if (!ok) {
                av_frame_unref(filtered);
            }
        }
    }

    /**
     * @return if a decoded frame has the data of all the planes of its format. Those
     *         of damaged AV1 videos may have no colors: the filters would end the
     *         process trying to read them.
     */
    static boolean isWhole(AVFrame frame) {
        int planes = av_pix_fmt_count_planes(frame.format());
        for (int i = 0; i < planes; i++) {
            if (frame.data(i) == null) {
                return false;
            }
        }
        return true;
    }

    /**
     * Prepares a decoded frame to be given to the filters: removes values that they
     * refuse, and crops it as its codec tells.
     *
     * @return its display matrix, which is removed from it, or null if it has none:
     *         the filters have to rotate and flip it as the matrix tells.
     */
    static int[] prepareFrame(AVFrame frame) throws IOException {
        if (!isWhole(frame)) {
            throw new IOException("Frame without all its data");
        }
        // Reserved or invalid values
        if (frame.colorspace() == AVCOL_SPC_RESERVED || av_color_space_name(frame.colorspace()) == null) {
            frame.colorspace(AVCOL_SPC_UNSPECIFIED);
        }
        // Those that the scaler can't convert, e.g. YCgCo and ICtCp: the colors are then a
        // bit wrong, but the picture is seen
        if (frame.colorspace() == 8 || frame.colorspace() >= 10) {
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
        // The logarithmic ones, 9 and 10, are refused too
        if (transfer == AVCOL_TRC_RESERVED || transfer == AVCOL_TRC_RESERVED0 || transfer == 9 || transfer == 10
                || av_color_transfer_name(transfer) == null) {
            frame.color_trc(AVCOL_TRC_UNSPECIFIED);
        }
        check(av_frame_apply_cropping(frame, AV_FRAME_CROP_UNALIGNED));

        AVFrameSideData sideData = av_frame_get_side_data(frame, AV_FRAME_DATA_DISPLAYMATRIX);
        int[] frameMatrix = null;
        if (sideData != null && sideData.size() >= 9 * Integer.BYTES) {
            frameMatrix = ints(sideData.data(), 9);
        }
        av_frame_remove_side_data(frame, AV_FRAME_DATA_DISPLAYMATRIX);
        return frameMatrix;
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

        String filters = getCropFilter(stream.codecpar(), lowres) + getRotationFilters(matrix) + "scale=" + outWidth
                + ":" + outHeight + (frame.color_trc() == AVCOL_TRC_LINEAR ? FROM_LINEAR : "") + ",format=bgr24";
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
     * @param lowres
     *            the reduced resolution, as a power of 2, the frames are decoded at.
     * @return the filter that applies the cropping stored in the file, followed by
     *         a comma, or an empty string if there is none.
     */
    static String getCropFilter(AVCodecParameters parameters, int lowres) {
        AVPacketSideData cropping = av_packet_side_data_get(parameters.coded_side_data(),
                parameters.nb_coded_side_data(), AV_PKT_DATA_FRAME_CROPPING);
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
        // Only if something is left: the frames may not have the size that the file
        // tells. Less than 2 pixels can't be cropped in most formats
        String fitsWidth = "if(gt(iw," + (left + right + 1) + "),";
        String fitsHeight = "if(gt(ih," + (top + bottom + 1) + "),";
        return "crop=w='" + fitsWidth + "iw-" + (left + right) + ",iw)':h='" + fitsHeight + "ih-" + (top + bottom)
                + ",ih)':x='" + fitsWidth + left + ",0)':y='" + fitsHeight + top + ",0)',";
    }

    /**
     * @param matrix
     *            display matrix of the frames, or null.
     * @return the filters that rotate and flip the frames as their display matrix
     *         tells, each followed by a comma, as the FFmpeg program does.
     */
    static String getRotationFilters(int[] matrix) {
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
        if (blackThumb != null) {
            av_frame_free(blackThumb);
            blackThumb = null;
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
        if (file != null) {
            try {
                file.close();
            } catch (IOException e) {
                // It was only read
            }
        }
        arena.close();
    }
}
