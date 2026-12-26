package iped.engine.task.video;

import static iped.engine.task.video.FFmpegHeaders.*;
import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SegmentAllocator;
import java.lang.foreign.StructLayout;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/**
 * The part of the C API of the FFmpeg libraries used for the video thumbs and by
 * the media player, called in-process through the Foreign Function and Memory
 * API, with the names of the C API: its functions, and classes that wrap the
 * pointers to the structs whose fields are read or written, with methods named
 * after the fields. The constants are in {@link FFmpegHeaders}.
 * <p>
 * A NULL pointer to a struct is a null object. The functions that take a
 * pointer to a pointer, e.g. to free a struct and set the pointer to NULL,
 * update the object they get.
 * <p>
 * The fields are at the offsets of FFmpeg 9 (see {@link FFmpegHeaders}), which
 * FFmpeg keeps within a major version: new fields are added at the end of the
 * structs. {@link #init} refuses libraries of another major version, or older
 * than the headers the offsets come from, and checks some offsets against the
 * values that FFmpeg gives new structs.
 */
final class FFmpegApi {

    private static final StructLayout AV_RATIONAL = MemoryLayout.structLayout(JAVA_INT.withName("num"),
            JAVA_INT.withName("den"));

    // As av_make_error_string() of the C API
    private static final int AV_ERROR_MAX_STRING_SIZE = 64;

    private static final int MAX_LAYOUT_NAME = 1024;

    private static SymbolLookup symbols;

    private FFmpegApi() {
    }

    /**
     * Binds the functions of the loaded libraries and checks them.
     *
     * @throws UnsatisfiedLinkError
     *             if a function is missing, or if the libraries are not of a
     *             version whose structs are known.
     */
    static void init(SymbolLookup lookup) {
        symbols = lookup;
        try {
            H.init();
        } catch (ExceptionInInitializerError e) {
            UnsatisfiedLinkError error = new UnsatisfiedLinkError(String.valueOf(e.getCause()));
            error.initCause(e.getCause());
            throw error;
        }
        checkVersion("libavutil", avutil_version(), LIBAVUTIL_VERSION_MAJOR, LIBAVUTIL_VERSION_MINOR);
        checkVersion("libavcodec", avcodec_version(), LIBAVCODEC_VERSION_MAJOR, LIBAVCODEC_VERSION_MINOR);
        checkVersion("libavformat", avformat_version(), LIBAVFORMAT_VERSION_MAJOR, LIBAVFORMAT_VERSION_MINOR);
        checkVersion("libavfilter", avfilter_version(), LIBAVFILTER_VERSION_MAJOR, LIBAVFILTER_VERSION_MINOR);
        checkLayout();
    }

    private static void checkVersion(String name, int version, int major, int minor) {
        int libraryMajor = version >>> 16;
        int libraryMinor = (version >>> 8) & 0xff;
        if (libraryMajor != major || libraryMinor < minor) {
            throw new UnsatisfiedLinkError(name + " " + libraryMajor + "." + libraryMinor + " found, " + major + "."
                    + minor + " or a later " + major + ".x is needed");
        }
    }

    /**
     * Checks fields of new structs whose values FFmpeg sets: if they are not found,
     * their offsets are not those of the libraries.
     */
    private static void checkLayout() {
        AVPacket packet = av_packet_alloc();
        AVFrame frame = av_frame_alloc();
        AVCodecContext context = avcodec_alloc_context3(null);
        try {
            if (packet == null || frame == null || context == null) {
                throw new OutOfMemoryError("FFmpeg structs");
            }
            AVRational unknown = new AVRational(0, 1);
            checkLayout("AVPacket",
                    packet.pts() == AV_NOPTS_VALUE && packet.dts() == AV_NOPTS_VALUE && packet.pos() == -1
                            && packet.size() == 0 && packet.stream_index() == 0 && packet.flags() == 0
                            && packet.duration() == 0 && packet.side_data_elems() == 0);
            checkLayout("AVFrame", frame.data(0) == null && frame.pts() == AV_NOPTS_VALUE
                    && frame.best_effort_timestamp() == AV_NOPTS_VALUE && frame.format() == -1 && frame.width() == 0
                    && frame.height() == 0 && frame.time_base().equals(unknown)
                    && frame.sample_aspect_ratio().equals(unknown) && frame.color_range() == AVCOL_RANGE_UNSPECIFIED
                    && frame.color_primaries() == AVCOL_PRI_UNSPECIFIED && frame.color_trc() == AVCOL_TRC_UNSPECIFIED
                    && frame.colorspace() == AVCOL_SPC_UNSPECIFIED && frame.flags() == 0 && frame.duration() == 0
                    && frame.alpha_mode() == 0);
            checkLayout("AVCodecContext",
                    context.apply_cropping() == 1 && context.lowres() == 0 && context.has_b_frames() == 0
                            && context.skip_frame() == AVDISCARD_DEFAULT
                            && context.sample_aspect_ratio().equals(unknown) && context.pkt_timebase().equals(unknown));
        } finally {
            av_packet_free(packet);
            av_frame_free(frame);
            avcodec_free_context(context);
        }
    }

    private static void checkLayout(String struct, boolean ok) {
        if (!ok) {
            throw new UnsatisfiedLinkError("Unexpected layout of " + struct + " in the FFmpeg libraries");
        }
    }

    private static MethodHandle handle(String name, FunctionDescriptor descriptor) {
        MemorySegment function = symbols.find(name)
                .orElseThrow(() -> new UnsatisfiedLinkError("FFmpeg function not found: " + name));
        return Linker.nativeLinker().downcallHandle(function, descriptor);
    }

    /**
     * The functions, bound when this class is initialized.
     */
    private static final class H {
        // libavutil
        static final MethodHandle avutil_version = handle("avutil_version", FunctionDescriptor.of(JAVA_INT));
        static final MethodHandle av_version_info = handle("av_version_info", FunctionDescriptor.of(ADDRESS));
        static final MethodHandle av_log_set_level = handle("av_log_set_level", FunctionDescriptor.ofVoid(JAVA_INT));
        static final MethodHandle av_max_alloc = handle("av_max_alloc", FunctionDescriptor.ofVoid(JAVA_LONG));
        static final MethodHandle av_malloc = handle("av_malloc", FunctionDescriptor.of(ADDRESS, JAVA_LONG));
        static final MethodHandle av_free = handle("av_free", FunctionDescriptor.ofVoid(ADDRESS));
        static final MethodHandle av_dict_set = handle("av_dict_set",
                FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS, JAVA_INT));
        static final MethodHandle av_dict_free = handle("av_dict_free", FunctionDescriptor.ofVoid(ADDRESS));
        static final MethodHandle av_dict_iterate = handle("av_dict_iterate",
                FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS));
        static final MethodHandle av_frame_alloc = handle("av_frame_alloc", FunctionDescriptor.of(ADDRESS));
        static final MethodHandle av_frame_free = handle("av_frame_free", FunctionDescriptor.ofVoid(ADDRESS));
        static final MethodHandle av_frame_unref = handle("av_frame_unref", FunctionDescriptor.ofVoid(ADDRESS));
        static final MethodHandle av_frame_move_ref = handle("av_frame_move_ref",
                FunctionDescriptor.ofVoid(ADDRESS, ADDRESS));
        static final MethodHandle av_frame_apply_cropping = handle("av_frame_apply_cropping",
                FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT));
        static final MethodHandle av_frame_get_side_data = handle("av_frame_get_side_data",
                FunctionDescriptor.of(ADDRESS, ADDRESS, JAVA_INT));
        static final MethodHandle av_frame_remove_side_data = handle("av_frame_remove_side_data",
                FunctionDescriptor.ofVoid(ADDRESS, JAVA_INT));
        static final MethodHandle av_display_rotation_get = handle("av_display_rotation_get",
                FunctionDescriptor.of(JAVA_DOUBLE, ADDRESS));
        static final MethodHandle av_rescale = handle("av_rescale",
                FunctionDescriptor.of(JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG));
        static final MethodHandle av_strerror = handle("av_strerror",
                FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_LONG));
        static final MethodHandle av_get_sample_fmt_name = handle("av_get_sample_fmt_name",
                FunctionDescriptor.of(ADDRESS, JAVA_INT));
        static final MethodHandle av_channel_layout_describe = handle("av_channel_layout_describe",
                FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_LONG));
        static final MethodHandle av_pix_fmt_count_planes = handle("av_pix_fmt_count_planes",
                FunctionDescriptor.of(JAVA_INT, JAVA_INT));
        static final MethodHandle av_color_space_name = handle("av_color_space_name",
                FunctionDescriptor.of(ADDRESS, JAVA_INT));
        static final MethodHandle av_color_primaries_name = handle("av_color_primaries_name",
                FunctionDescriptor.of(ADDRESS, JAVA_INT));
        static final MethodHandle av_color_transfer_name = handle("av_color_transfer_name",
                FunctionDescriptor.of(ADDRESS, JAVA_INT));

        // libavcodec
        static final MethodHandle avcodec_version = handle("avcodec_version", FunctionDescriptor.of(JAVA_INT));
        static final MethodHandle av_packet_alloc = handle("av_packet_alloc", FunctionDescriptor.of(ADDRESS));
        static final MethodHandle av_packet_free = handle("av_packet_free", FunctionDescriptor.ofVoid(ADDRESS));
        static final MethodHandle av_packet_unref = handle("av_packet_unref", FunctionDescriptor.ofVoid(ADDRESS));
        static final MethodHandle av_packet_move_ref = handle("av_packet_move_ref",
                FunctionDescriptor.ofVoid(ADDRESS, ADDRESS));
        static final MethodHandle av_packet_get_side_data = handle("av_packet_get_side_data",
                FunctionDescriptor.of(ADDRESS, ADDRESS, JAVA_INT, ADDRESS));
        static final MethodHandle av_packet_new_side_data = handle("av_packet_new_side_data",
                FunctionDescriptor.of(ADDRESS, ADDRESS, JAVA_INT, JAVA_LONG));
        static final MethodHandle av_packet_side_data_get = handle("av_packet_side_data_get",
                FunctionDescriptor.of(ADDRESS, ADDRESS, JAVA_INT, JAVA_INT));
        static final MethodHandle avcodec_find_decoder = handle("avcodec_find_decoder",
                FunctionDescriptor.of(ADDRESS, JAVA_INT));
        static final MethodHandle avcodec_descriptor_get = handle("avcodec_descriptor_get",
                FunctionDescriptor.of(ADDRESS, JAVA_INT));
        static final MethodHandle avcodec_alloc_context3 = handle("avcodec_alloc_context3",
                FunctionDescriptor.of(ADDRESS, ADDRESS));
        static final MethodHandle avcodec_free_context = handle("avcodec_free_context",
                FunctionDescriptor.ofVoid(ADDRESS));
        static final MethodHandle avcodec_parameters_to_context = handle("avcodec_parameters_to_context",
                FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
        static final MethodHandle avcodec_open2 = handle("avcodec_open2",
                FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS));
        static final MethodHandle avcodec_send_packet = handle("avcodec_send_packet",
                FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
        static final MethodHandle avcodec_receive_frame = handle("avcodec_receive_frame",
                FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
        static final MethodHandle avcodec_flush_buffers = handle("avcodec_flush_buffers",
                FunctionDescriptor.ofVoid(ADDRESS));

        // libavformat
        static final MethodHandle avformat_version = handle("avformat_version", FunctionDescriptor.of(JAVA_INT));
        static final MethodHandle avformat_alloc_context = handle("avformat_alloc_context",
                FunctionDescriptor.of(ADDRESS));
        static final MethodHandle avformat_open_input = handle("avformat_open_input",
                FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS));
        static final MethodHandle avformat_close_input = handle("avformat_close_input",
                FunctionDescriptor.ofVoid(ADDRESS));
        static final MethodHandle avformat_find_stream_info = handle("avformat_find_stream_info",
                FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
        static final MethodHandle av_find_input_format = handle("av_find_input_format",
                FunctionDescriptor.of(ADDRESS, ADDRESS));
        static final MethodHandle av_find_best_stream = handle("av_find_best_stream",
                FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT));
        static final MethodHandle av_read_frame = handle("av_read_frame",
                FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
        static final MethodHandle avformat_seek_file = handle("avformat_seek_file",
                FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT));
        static final MethodHandle av_guess_frame_rate = handle("av_guess_frame_rate",
                FunctionDescriptor.of(AV_RATIONAL, ADDRESS, ADDRESS, ADDRESS));
        static final MethodHandle av_index_search_timestamp = handle("av_index_search_timestamp",
                FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_LONG, JAVA_INT));
        static final MethodHandle avformat_index_get_entries_count = handle("avformat_index_get_entries_count",
                FunctionDescriptor.of(JAVA_INT, ADDRESS));
        static final MethodHandle avformat_index_get_entry = handle("avformat_index_get_entry",
                FunctionDescriptor.of(ADDRESS, ADDRESS, JAVA_INT));
        static final MethodHandle avio_alloc_context = handle("avio_alloc_context",
                FunctionDescriptor.of(ADDRESS, ADDRESS, JAVA_INT, JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS));
        static final MethodHandle avio_context_free = handle("avio_context_free", FunctionDescriptor.ofVoid(ADDRESS));

        // libavfilter
        static final MethodHandle avfilter_version = handle("avfilter_version", FunctionDescriptor.of(JAVA_INT));
        static final MethodHandle avfilter_get_by_name = handle("avfilter_get_by_name",
                FunctionDescriptor.of(ADDRESS, ADDRESS));
        static final MethodHandle avfilter_graph_alloc = handle("avfilter_graph_alloc", FunctionDescriptor.of(ADDRESS));
        static final MethodHandle avfilter_graph_alloc_filter = handle("avfilter_graph_alloc_filter",
                FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS, ADDRESS));
        static final MethodHandle avfilter_graph_free = handle("avfilter_graph_free",
                FunctionDescriptor.ofVoid(ADDRESS));
        static final MethodHandle avfilter_graph_parse2 = handle("avfilter_graph_parse2",
                FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS));
        static final MethodHandle avfilter_graph_config = handle("avfilter_graph_config",
                FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
        static final MethodHandle avfilter_init_dict = handle("avfilter_init_dict",
                FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
        static final MethodHandle avfilter_link = handle("avfilter_link",
                FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, ADDRESS, JAVA_INT));
        static final MethodHandle avfilter_inout_free = handle("avfilter_inout_free",
                FunctionDescriptor.ofVoid(ADDRESS));
        static final MethodHandle av_buffersrc_parameters_alloc = handle("av_buffersrc_parameters_alloc",
                FunctionDescriptor.of(ADDRESS));
        static final MethodHandle av_buffersrc_parameters_set = handle("av_buffersrc_parameters_set",
                FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
        static final MethodHandle av_buffersrc_add_frame_flags = handle("av_buffersrc_add_frame_flags",
                FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_INT));
        static final MethodHandle av_buffersink_get_frame_flags = handle("av_buffersink_get_frame_flags",
                FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_INT));

        static void init() {
            // Initializes the class
        }
    }

    private static RuntimeException rethrow(Throwable e) {
        if (e instanceof RuntimeException) {
            return (RuntimeException) e;
        }
        if (e instanceof Error) {
            throw (Error) e;
        }
        return new IllegalStateException(e);
    }

    // Pointers and memory

    // An argument of invokeExact must have the exact type: a conditional
    // expression there would have the type Object, so these give the pointers

    private static MemorySegment ptr(Struct struct) {
        return struct == null ? MemorySegment.NULL : struct.segment();
    }

    private static MemorySegment ptr(MemorySegment pointer) {
        return pointer == null ? MemorySegment.NULL : pointer;
    }

    private static boolean isNull(MemorySegment pointer) {
        return pointer.address() == 0;
    }

    /**
     * @return the string a pointer points to, in UTF-8, or null if it is NULL.
     */
    static String string(MemorySegment pointer) {
        return isNull(pointer) ? null : pointer.reinterpret(Long.MAX_VALUE).getString(0, StandardCharsets.UTF_8);
    }

    private static MemorySegment cString(Arena arena, String s, Charset charset) {
        byte[] bytes = s.getBytes(charset);
        MemorySegment segment = arena.allocate(bytes.length + 1L);
        MemorySegment.copy(bytes, 0, segment, JAVA_BYTE, 0, bytes.length);
        segment.set(JAVA_BYTE, bytes.length, (byte) 0);
        return segment;
    }

    private static MemorySegment cString(Arena arena, String s) {
        return s == null ? MemorySegment.NULL : cString(arena, s, StandardCharsets.UTF_8);
    }

    /**
     * @return a copy of the bytes a pointer points to.
     */
    static byte[] bytes(MemorySegment pointer, int length) {
        return pointer.reinterpret(length).toArray(JAVA_BYTE);
    }

    /**
     * Copies bytes to where a pointer points to.
     */
    static void putBytes(MemorySegment pointer, byte[] bytes) {
        MemorySegment.copy(bytes, 0, pointer.reinterpret(bytes.length), JAVA_BYTE, 0, bytes.length);
    }

    /**
     * @return a copy of the native ints a pointer points to.
     */
    static int[] ints(MemorySegment pointer, int length) {
        return pointer.reinterpret((long) length * Integer.BYTES).toArray(JAVA_INT);
    }

    /**
     * Calls a function that takes a pointer to the pointer of a struct, which it
     * may change, and points the struct to the new pointer.
     */
    private static int withPointerTo(Struct struct, PointerCall call) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment pointer = arena.allocateFrom(ADDRESS, ptr(struct));
            int ret = call.call(pointer);
            if (struct != null) {
                struct.set(pointer.get(ADDRESS, 0));
            }
            return ret;
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    private interface PointerCall {
        int call(MemorySegment pointer) throws Throwable;
    }

    // libavutil

    static int avutil_version() {
        try {
            return (int) H.avutil_version.invokeExact();
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    static String av_version_info() {
        try {
            return string((MemorySegment) H.av_version_info.invokeExact());
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    /**
     * @param max
     *            most bytes of each allocation made by the libraries.
     */
    static void av_max_alloc(long max) {
        try {
            H.av_max_alloc.invokeExact(max);
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    static void av_log_set_level(int level) {
        try {
            H.av_log_set_level.invokeExact(level);
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    /**
     * @return the memory allocated, or null if there is not enough.
     */
    static MemorySegment av_malloc(long size) {
        try {
            MemorySegment pointer = (MemorySegment) H.av_malloc.invokeExact(size);
            return isNull(pointer) ? null : pointer;
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    static void av_free(MemorySegment pointer) {
        try {
            H.av_free.invokeExact(ptr(pointer));
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    static void av_free(Struct struct) {
        av_free(ptr(struct));
    }

    static int av_dict_set(AVDictionary dictionary, String key, String value, int flags) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment k = cString(arena, key);
            MemorySegment v = cString(arena, value);
            return withPointerTo(dictionary, pointer -> (int) H.av_dict_set.invokeExact(pointer, k, v, flags));
        }
    }

    static void av_dict_free(AVDictionary dictionary) {
        withPointerTo(dictionary, pointer -> {
            H.av_dict_free.invokeExact(pointer);
            return 0;
        });
    }

    /**
     * @return the entry after prev, the first one if it is null, or null at the
     *         end.
     */
    static AVDictionaryEntry av_dict_iterate(AVDictionary dictionary, AVDictionaryEntry prev) {
        try {
            return AVDictionaryEntry.of((MemorySegment) H.av_dict_iterate.invokeExact(ptr(dictionary), ptr(prev)));
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    static AVFrame av_frame_alloc() {
        try {
            return AVFrame.of((MemorySegment) H.av_frame_alloc.invokeExact());
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    static void av_frame_free(AVFrame frame) {
        withPointerTo(frame, pointer -> {
            H.av_frame_free.invokeExact(pointer);
            return 0;
        });
    }

    static void av_frame_unref(AVFrame frame) {
        try {
            H.av_frame_unref.invokeExact(frame.segment());
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    static void av_frame_move_ref(AVFrame dst, AVFrame src) {
        try {
            H.av_frame_move_ref.invokeExact(dst.segment(), src.segment());
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    static int av_frame_apply_cropping(AVFrame frame, int flags) {
        try {
            return (int) H.av_frame_apply_cropping.invokeExact(frame.segment(), flags);
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    static AVFrameSideData av_frame_get_side_data(AVFrame frame, int type) {
        try {
            return AVFrameSideData.of((MemorySegment) H.av_frame_get_side_data.invokeExact(frame.segment(), type));
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    static void av_frame_remove_side_data(AVFrame frame, int type) {
        try {
            H.av_frame_remove_side_data.invokeExact(frame.segment(), type);
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    /**
     * @param matrix
     *            pointer to a display matrix, 9 native ints.
     */
    static double av_display_rotation_get(MemorySegment matrix) {
        try {
            return (double) H.av_display_rotation_get.invokeExact(matrix);
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    static double av_display_rotation_get(int[] matrix) {
        try (Arena arena = Arena.ofConfined()) {
            return av_display_rotation_get(arena.allocateFrom(JAVA_INT, matrix));
        }
    }

    static long av_rescale(long a, long b, long c) {
        try {
            return (long) H.av_rescale.invokeExact(a, b, c);
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    /**
     * @return the description of an error code.
     */
    static String av_strerror(int error) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment text = arena.allocate(AV_ERROR_MAX_STRING_SIZE);
            // It describes unknown errors too
            int ret = (int) H.av_strerror.invokeExact(error, text, text.byteSize());
            return ret < 0 ? "Error number " + error : text.getString(0, StandardCharsets.UTF_8);
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    /**
     * @return the name of a sample format, or null if it is not known.
     */
    static String av_get_sample_fmt_name(int format) {
        try {
            return string((MemorySegment) H.av_get_sample_fmt_name.invokeExact(format));
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    /**
     * @return the name of a channel layout, e.g. stereo, or null if it is not
     *         valid.
     */
    static String av_channel_layout_describe(AVChannelLayout layout) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment text = arena.allocate(MAX_LAYOUT_NAME);
            int ret = (int) H.av_channel_layout_describe.invokeExact(layout.segment(), text, text.byteSize());
            return ret < 0 || ret > text.byteSize() ? null : text.getString(0, StandardCharsets.UTF_8);
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    static int av_pix_fmt_count_planes(int format) {
        try {
            return (int) H.av_pix_fmt_count_planes.invokeExact(format);
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    static String av_color_space_name(int space) {
        try {
            return string((MemorySegment) H.av_color_space_name.invokeExact(space));
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    static String av_color_primaries_name(int primaries) {
        try {
            return string((MemorySegment) H.av_color_primaries_name.invokeExact(primaries));
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    static String av_color_transfer_name(int transfer) {
        try {
            return string((MemorySegment) H.av_color_transfer_name.invokeExact(transfer));
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    // libavcodec

    static int avcodec_version() {
        try {
            return (int) H.avcodec_version.invokeExact();
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    static AVPacket av_packet_alloc() {
        try {
            return AVPacket.of((MemorySegment) H.av_packet_alloc.invokeExact());
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    static void av_packet_free(AVPacket packet) {
        withPointerTo(packet, pointer -> {
            H.av_packet_free.invokeExact(pointer);
            return 0;
        });
    }

    static void av_packet_unref(AVPacket packet) {
        try {
            H.av_packet_unref.invokeExact(packet.segment());
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    static void av_packet_move_ref(AVPacket dst, AVPacket src) {
        try {
            H.av_packet_move_ref.invokeExact(dst.segment(), src.segment());
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    /**
     * @param size
     *            where the size of the side data is written, a native size_t, or
     *            NULL.
     * @return the side data of a type, or null if the packet has none.
     */
    static MemorySegment av_packet_get_side_data(AVPacket packet, int type, MemorySegment size) {
        try {
            MemorySegment data = (MemorySegment) H.av_packet_get_side_data.invokeExact(packet.segment(), type,
                    ptr(size));
            return isNull(data) ? null : data;
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    /**
     * @return the side data added, or null if there was not enough memory.
     */
    static MemorySegment av_packet_new_side_data(AVPacket packet, int type, long size) {
        try {
            MemorySegment data = (MemorySegment) H.av_packet_new_side_data.invokeExact(packet.segment(), type, size);
            return isNull(data) ? null : data;
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    /**
     * @param sideData
     *            pointer to an array of side data.
     */
    static AVPacketSideData av_packet_side_data_get(MemorySegment sideData, int count, int type) {
        try {
            return AVPacketSideData
                    .of((MemorySegment) H.av_packet_side_data_get.invokeExact(ptr(sideData), count, type));
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    static AVCodec avcodec_find_decoder(int id) {
        try {
            return AVCodec.of((MemorySegment) H.avcodec_find_decoder.invokeExact(id));
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    static AVCodecDescriptor avcodec_descriptor_get(int id) {
        try {
            return AVCodecDescriptor.of((MemorySegment) H.avcodec_descriptor_get.invokeExact(id));
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    static AVCodecContext avcodec_alloc_context3(AVCodec codec) {
        try {
            return AVCodecContext.of((MemorySegment) H.avcodec_alloc_context3.invokeExact(ptr(codec)));
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    static void avcodec_free_context(AVCodecContext context) {
        withPointerTo(context, pointer -> {
            H.avcodec_free_context.invokeExact(pointer);
            return 0;
        });
    }

    static int avcodec_parameters_to_context(AVCodecContext context, AVCodecParameters parameters) {
        try {
            return (int) H.avcodec_parameters_to_context.invokeExact(context.segment(), parameters.segment());
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    /**
     * @param options
     *            updated with the options not used.
     */
    static int avcodec_open2(AVCodecContext context, AVCodec codec, AVDictionary options) {
        return withPointerTo(options,
                pointer -> (int) H.avcodec_open2.invokeExact(context.segment(), ptr(codec), pointer));
    }

    /**
     * @param packet
     *            null to tell the decoder that the input ended.
     */
    static int avcodec_send_packet(AVCodecContext context, AVPacket packet) {
        try {
            return (int) H.avcodec_send_packet.invokeExact(context.segment(), ptr(packet));
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    static int avcodec_receive_frame(AVCodecContext context, AVFrame frame) {
        try {
            return (int) H.avcodec_receive_frame.invokeExact(context.segment(), frame.segment());
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    static void avcodec_flush_buffers(AVCodecContext context) {
        try {
            H.avcodec_flush_buffers.invokeExact(context.segment());
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    // libavformat

    static int avformat_version() {
        try {
            return (int) H.avformat_version.invokeExact();
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    static AVFormatContext avformat_alloc_context() {
        try {
            return AVFormatContext.of((MemorySegment) H.avformat_alloc_context.invokeExact());
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    /**
     * @param input
     *            allocated by {@link #avformat_alloc_context}: freed and set to
     *            NULL if it fails.
     * @param charset
     *            of the bytes of the URL that the libraries get.
     * @param options
     *            updated with the options not used.
     */
    static int avformat_open_input(AVFormatContext input, String url, Charset charset, AVInputFormat format,
            AVDictionary options) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment urlBytes = cString(arena, url, charset);
            MemorySegment inputPointer = arena.allocateFrom(ADDRESS, ptr(input));
            int ret = withPointerTo(options,
                    pointer -> (int) H.avformat_open_input.invokeExact(inputPointer, urlBytes, ptr(format), pointer));
            input.set(inputPointer.get(ADDRESS, 0));
            return ret;
        }
    }

    static void avformat_close_input(AVFormatContext input) {
        withPointerTo(input, pointer -> {
            H.avformat_close_input.invokeExact(pointer);
            return 0;
        });
    }

    /**
     * Without options.
     */
    static int avformat_find_stream_info(AVFormatContext input) {
        try {
            return (int) H.avformat_find_stream_info.invokeExact(input.segment(), MemorySegment.NULL);
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    static AVInputFormat av_find_input_format(String name) {
        try (Arena arena = Arena.ofConfined()) {
            return AVInputFormat.of((MemorySegment) H.av_find_input_format.invokeExact(cString(arena, name)));
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    /**
     * @param decoder
     *            where the decoder of the stream found is written, a native
     *            pointer, or NULL. If not NULL, only the streams that have a
     *            decoder are chosen.
     */
    static int av_find_best_stream(AVFormatContext input, int type, int wanted, int related, MemorySegment decoder,
            int flags) {
        try {
            return (int) H.av_find_best_stream.invokeExact(input.segment(), type, wanted, related, decoder, flags);
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    static int av_read_frame(AVFormatContext input, AVPacket packet) {
        try {
            return (int) H.av_read_frame.invokeExact(input.segment(), packet.segment());
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    static int avformat_seek_file(AVFormatContext input, int streamIndex, long minTs, long ts, long maxTs, int flags) {
        try {
            return (int) H.avformat_seek_file.invokeExact(input.segment(), streamIndex, minTs, ts, maxTs, flags);
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    static AVRational av_guess_frame_rate(AVFormatContext input, AVStream stream, AVFrame frame) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment rate = (MemorySegment) H.av_guess_frame_rate.invokeExact((SegmentAllocator) arena,
                    input.segment(), stream.segment(), ptr(frame));
            return new AVRational(rate.get(JAVA_INT, AVRational_num), rate.get(JAVA_INT, AVRational_den));
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    static int av_index_search_timestamp(AVStream stream, long timestamp, int flags) {
        try {
            return (int) H.av_index_search_timestamp.invokeExact(stream.segment(), timestamp, flags);
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    static int avformat_index_get_entries_count(AVStream stream) {
        try {
            return (int) H.avformat_index_get_entries_count.invokeExact(stream.segment());
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    static AVIndexEntry avformat_index_get_entry(AVStream stream, int index) {
        try {
            return AVIndexEntry.of((MemorySegment) H.avformat_index_get_entry.invokeExact(stream.segment(), index));
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    /**
     * @param read
     *            function pointer, or NULL.
     * @param write
     *            function pointer, or NULL.
     * @param seek
     *            function pointer, or NULL.
     */
    static AVIOContext avio_alloc_context(MemorySegment buffer, int bufferSize, int writeFlag, MemorySegment opaque,
            MemorySegment read, MemorySegment write, MemorySegment seek) {
        try {
            return AVIOContext.of((MemorySegment) H.avio_alloc_context.invokeExact(buffer, bufferSize, writeFlag,
                    opaque, read, write, seek));
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    static void avio_context_free(AVIOContext context) {
        withPointerTo(context, pointer -> {
            H.avio_context_free.invokeExact(pointer);
            return 0;
        });
    }

    // libavfilter

    static int avfilter_version() {
        try {
            return (int) H.avfilter_version.invokeExact();
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    static AVFilter avfilter_get_by_name(String name) {
        try (Arena arena = Arena.ofConfined()) {
            return AVFilter.of((MemorySegment) H.avfilter_get_by_name.invokeExact(cString(arena, name)));
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    static AVFilterGraph avfilter_graph_alloc() {
        try {
            return AVFilterGraph.of((MemorySegment) H.avfilter_graph_alloc.invokeExact());
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    static AVFilterContext avfilter_graph_alloc_filter(AVFilterGraph graph, AVFilter filter, String name) {
        try (Arena arena = Arena.ofConfined()) {
            return AVFilterContext.of((MemorySegment) H.avfilter_graph_alloc_filter.invokeExact(graph.segment(),
                    ptr(filter), cString(arena, name)));
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    static void avfilter_graph_free(AVFilterGraph graph) {
        withPointerTo(graph, pointer -> {
            H.avfilter_graph_free.invokeExact(pointer);
            return 0;
        });
    }

    /**
     * @param inputs
     *            set to the open inputs of the graph parsed.
     * @param outputs
     *            set to the open outputs of the graph parsed.
     */
    static int avfilter_graph_parse2(AVFilterGraph graph, String filters, AVFilterInOut inputs, AVFilterInOut outputs) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment filtersString = cString(arena, filters);
            MemorySegment inputsPointer = arena.allocateFrom(ADDRESS, ptr(inputs));
            return withPointerTo(outputs, pointer -> {
                int ret = (int) H.avfilter_graph_parse2.invokeExact(graph.segment(), filtersString, inputsPointer,
                        pointer);
                inputs.set(inputsPointer.get(ADDRESS, 0));
                return ret;
            });
        }
    }

    static int avfilter_graph_config(AVFilterGraph graph) {
        try {
            return (int) H.avfilter_graph_config.invokeExact(graph.segment(), MemorySegment.NULL);
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    /**
     * @param options
     *            null for none.
     */
    static int avfilter_init_dict(AVFilterContext context, AVDictionary options) {
        if (options == null) {
            try {
                return (int) H.avfilter_init_dict.invokeExact(context.segment(), MemorySegment.NULL);
            } catch (Throwable e) {
                throw rethrow(e);
            }
        }
        return withPointerTo(options, pointer -> (int) H.avfilter_init_dict.invokeExact(context.segment(), pointer));
    }

    static int avfilter_link(AVFilterContext src, int srcPad, AVFilterContext dst, int dstPad) {
        try {
            return (int) H.avfilter_link.invokeExact(src.segment(), srcPad, dst.segment(), dstPad);
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    static void avfilter_inout_free(AVFilterInOut inOut) {
        withPointerTo(inOut, pointer -> {
            H.avfilter_inout_free.invokeExact(pointer);
            return 0;
        });
    }

    static AVBufferSrcParameters av_buffersrc_parameters_alloc() {
        try {
            return AVBufferSrcParameters.of((MemorySegment) H.av_buffersrc_parameters_alloc.invokeExact());
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    static int av_buffersrc_parameters_set(AVFilterContext source, AVBufferSrcParameters parameters) {
        try {
            return (int) H.av_buffersrc_parameters_set.invokeExact(source.segment(), parameters.segment());
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    static int av_buffersrc_add_frame_flags(AVFilterContext source, AVFrame frame, int flags) {
        try {
            return (int) H.av_buffersrc_add_frame_flags.invokeExact(source.segment(), ptr(frame), flags);
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    static int av_buffersink_get_frame_flags(AVFilterContext sink, AVFrame frame, int flags) {
        try {
            return (int) H.av_buffersink_get_frame_flags.invokeExact(sink.segment(), frame.segment(), flags);
        } catch (Throwable e) {
            throw rethrow(e);
        }
    }

    // Structs

    /**
     * An AVRational, which the C API passes by value.
     */
    record AVRational(int num, int den) {
    }

    /**
     * The rows of a plane of a frame, from the top one. Some decoders give planes
     * stored bottom-up, with a negative line size, e.g. that of uncompressed AVI
     * files, which the filters pass on as they are.
     *
     * @param data
     *            the memory of the rows, from the lowest address.
     * @param top
     *            offset of the first row in data.
     * @param linesize
     *            distance from a row to the next one, negative if bottom-up.
     */
    record Plane(MemorySegment data, long top, int linesize) {

        /**
         * Copies the first bytes of a row.
         */
        void getRow(int y, byte[] dst, int offset, int length) {
            MemorySegment.copy(data, JAVA_BYTE, top + (long) y * linesize, dst, offset, length);
        }
    }

    /**
     * A pointer to a struct, whose fields are read in a segment of the size of the
     * struct. When it points to NULL, the segment is empty and reading a field
     * fails.
     */
    abstract static class Struct {

        private final long size;
        private MemorySegment segment;

        Struct(MemorySegment pointer, long size) {
            this.size = size;
            set(pointer);
        }

        final void set(MemorySegment pointer) {
            segment = isNull(pointer) ? MemorySegment.NULL : pointer.reinterpret(size);
        }

        final MemorySegment segment() {
            return segment;
        }

        final long address() {
            return segment.address();
        }

        final int getInt(long offset) {
            return segment.get(JAVA_INT, offset);
        }

        final void setInt(long offset, int value) {
            segment.set(JAVA_INT, offset, value);
        }

        final long getLong(long offset) {
            return segment.get(JAVA_LONG, offset);
        }

        final void setLong(long offset, long value) {
            segment.set(JAVA_LONG, offset, value);
        }

        final MemorySegment getPointer(long offset) {
            return segment.get(ADDRESS, offset);
        }

        final void setPointer(long offset, MemorySegment value) {
            segment.set(ADDRESS, offset, value);
        }

        /**
         * @return null if the pointer is NULL.
         */
        final MemorySegment getNullablePointer(long offset) {
            MemorySegment pointer = getPointer(offset);
            return isNull(pointer) ? null : pointer;
        }

        final AVRational getRational(long offset) {
            return new AVRational(getInt(offset + AVRational_num), getInt(offset + AVRational_den));
        }

        final void setRational(long offset, AVRational value) {
            setInt(offset + AVRational_num, value.num());
            setInt(offset + AVRational_den, value.den());
        }

        final String getString(long offset) {
            return string(getPointer(offset));
        }
    }

    static final class AVFormatContext extends Struct {

        private AVFormatContext(MemorySegment pointer) {
            super(pointer, AVFormatContext_SIZE);
        }

        static AVFormatContext of(MemorySegment pointer) {
            return isNull(pointer) ? null : new AVFormatContext(pointer);
        }

        AVInputFormat iformat() {
            return AVInputFormat.of(getPointer(AVFormatContext_iformat));
        }

        AVIOContext pb() {
            return AVIOContext.of(getPointer(AVFormatContext_pb));
        }

        void pb(AVIOContext pb) {
            setPointer(AVFormatContext_pb, ptr(pb));
        }

        int nb_streams() {
            return getInt(AVFormatContext_nb_streams);
        }

        AVStream streams(int i) {
            int count = nb_streams();
            if (i < 0 || i >= count) {
                throw new IndexOutOfBoundsException(i);
            }
            MemorySegment streams = getPointer(AVFormatContext_streams).reinterpret(count * ADDRESS.byteSize());
            return AVStream.of(streams.getAtIndex(ADDRESS, i));
        }

        long start_time() {
            return getLong(AVFormatContext_start_time);
        }

        long duration() {
            return getLong(AVFormatContext_duration);
        }

        int duration_estimation_method() {
            return getInt(AVFormatContext_duration_estimation_method);
        }

        AVDictionary metadata() {
            return AVDictionary.of(getPointer(AVFormatContext_metadata));
        }

        /**
         * Sets its interrupt_callback.
         */
        void interrupt_callback(MemorySegment callback, MemorySegment opaque) {
            setPointer(AVFormatContext_interrupt_callback + AVIOInterruptCB_callback, callback);
            setPointer(AVFormatContext_interrupt_callback + AVIOInterruptCB_opaque, opaque);
        }
    }

    static final class AVInputFormat extends Struct {

        private AVInputFormat(MemorySegment pointer) {
            super(pointer, AVInputFormat_SIZE);
        }

        static AVInputFormat of(MemorySegment pointer) {
            return isNull(pointer) ? null : new AVInputFormat(pointer);
        }

        String name() {
            return getString(AVInputFormat_name);
        }

        int flags() {
            return getInt(AVInputFormat_flags);
        }
    }

    /**
     * Only its first fields: its size differs between platforms.
     */
    static final class AVIOContext extends Struct {

        private AVIOContext(MemorySegment pointer) {
            super(pointer, AVIOContext_buffer + ADDRESS.byteSize());
        }

        static AVIOContext of(MemorySegment pointer) {
            return isNull(pointer) ? null : new AVIOContext(pointer);
        }

        MemorySegment buffer() {
            return getNullablePointer(AVIOContext_buffer);
        }
    }

    static final class AVStream extends Struct {

        private AVStream(MemorySegment pointer) {
            super(pointer, AVStream_SIZE);
        }

        static AVStream of(MemorySegment pointer) {
            return isNull(pointer) ? null : new AVStream(pointer);
        }

        AVCodecParameters codecpar() {
            return AVCodecParameters.of(getPointer(AVStream_codecpar));
        }

        AVRational time_base() {
            return getRational(AVStream_time_base);
        }

        long duration() {
            return getLong(AVStream_duration);
        }

        long nb_frames() {
            return getLong(AVStream_nb_frames);
        }

        int disposition() {
            return getInt(AVStream_disposition);
        }

        void discard(int discard) {
            setInt(AVStream_discard, discard);
        }

        AVRational sample_aspect_ratio() {
            return getRational(AVStream_sample_aspect_ratio);
        }

        AVDictionary metadata() {
            return AVDictionary.of(getPointer(AVStream_metadata));
        }

        AVRational avg_frame_rate() {
            return getRational(AVStream_avg_frame_rate);
        }

        /**
         * @return the packet kept in the stream.
         */
        AVPacket attached_pic() {
            return new AVPacket(segment().asSlice(AVStream_attached_pic, AVPacket_SIZE));
        }

        AVRational r_frame_rate() {
            return getRational(AVStream_r_frame_rate);
        }
    }

    static final class AVCodecParameters extends Struct {

        private AVCodecParameters(MemorySegment pointer) {
            super(pointer, AVCodecParameters_SIZE);
        }

        static AVCodecParameters of(MemorySegment pointer) {
            return isNull(pointer) ? null : new AVCodecParameters(pointer);
        }

        int codec_type() {
            return getInt(AVCodecParameters_codec_type);
        }

        int codec_id() {
            return getInt(AVCodecParameters_codec_id);
        }

        MemorySegment extradata() {
            return getNullablePointer(AVCodecParameters_extradata);
        }

        int extradata_size() {
            return getInt(AVCodecParameters_extradata_size);
        }

        /**
         * @return pointer to an array of nb_coded_side_data side data, or null.
         */
        MemorySegment coded_side_data() {
            return getNullablePointer(AVCodecParameters_coded_side_data);
        }

        int nb_coded_side_data() {
            return getInt(AVCodecParameters_nb_coded_side_data);
        }

        long bit_rate() {
            return getLong(AVCodecParameters_bit_rate);
        }

        int width() {
            return getInt(AVCodecParameters_width);
        }

        int height() {
            return getInt(AVCodecParameters_height);
        }

        AVChannelLayout ch_layout() {
            return new AVChannelLayout(segment().asSlice(AVCodecParameters_ch_layout, AVChannelLayout_SIZE));
        }

        int sample_rate() {
            return getInt(AVCodecParameters_sample_rate);
        }
    }

    /**
     * A channel layout, inside another struct.
     */
    static final class AVChannelLayout extends Struct {

        private AVChannelLayout(MemorySegment pointer) {
            super(pointer, AVChannelLayout_SIZE);
        }

        int order() {
            return getInt(AVChannelLayout_order);
        }

        int nb_channels() {
            return getInt(AVChannelLayout_nb_channels);
        }
    }

    static final class AVPacketSideData extends Struct {

        private AVPacketSideData(MemorySegment pointer) {
            super(pointer, AVPacketSideData_SIZE);
        }

        static AVPacketSideData of(MemorySegment pointer) {
            return isNull(pointer) ? null : new AVPacketSideData(pointer);
        }

        MemorySegment data() {
            return getNullablePointer(AVPacketSideData_data);
        }

        long size() {
            return getLong(AVPacketSideData_size);
        }

        int type() {
            return getInt(AVPacketSideData_type);
        }
    }

    static final class AVPacket extends Struct {

        private AVPacket(MemorySegment pointer) {
            super(pointer, AVPacket_SIZE);
        }

        static AVPacket of(MemorySegment pointer) {
            return isNull(pointer) ? null : new AVPacket(pointer);
        }

        long pts() {
            return getLong(AVPacket_pts);
        }

        void pts(long pts) {
            setLong(AVPacket_pts, pts);
        }

        long dts() {
            return getLong(AVPacket_dts);
        }

        void dts(long dts) {
            setLong(AVPacket_dts, dts);
        }

        int size() {
            return getInt(AVPacket_size);
        }

        int stream_index() {
            return getInt(AVPacket_stream_index);
        }

        int flags() {
            return getInt(AVPacket_flags);
        }

        int side_data_elems() {
            return getInt(AVPacket_side_data_elems);
        }

        long duration() {
            return getLong(AVPacket_duration);
        }

        long pos() {
            return getLong(AVPacket_pos);
        }
    }

    static final class AVCodec extends Struct {

        private AVCodec(MemorySegment pointer) {
            super(pointer, AVCodec_SIZE);
        }

        static AVCodec of(MemorySegment pointer) {
            return isNull(pointer) ? null : new AVCodec(pointer);
        }

        int capabilities() {
            return getInt(AVCodec_capabilities);
        }

        int max_lowres() {
            return segment().get(JAVA_BYTE, AVCodec_max_lowres) & 0xff;
        }
    }

    static final class AVCodecDescriptor extends Struct {

        private AVCodecDescriptor(MemorySegment pointer) {
            super(pointer, AVCodecDescriptor_SIZE);
        }

        static AVCodecDescriptor of(MemorySegment pointer) {
            return isNull(pointer) ? null : new AVCodecDescriptor(pointer);
        }

        String name() {
            return getString(AVCodecDescriptor_name);
        }

        /**
         * @return null if it has none.
         */
        String long_name() {
            return getString(AVCodecDescriptor_long_name);
        }

        int props() {
            return getInt(AVCodecDescriptor_props);
        }
    }

    static final class AVCodecContext extends Struct {

        private AVCodecContext(MemorySegment pointer) {
            super(pointer, AVCodecContext_SIZE);
        }

        static AVCodecContext of(MemorySegment pointer) {
            return isNull(pointer) ? null : new AVCodecContext(pointer);
        }

        AVRational pkt_timebase() {
            return getRational(AVCodecContext_pkt_timebase);
        }

        void pkt_timebase(AVRational timeBase) {
            setRational(AVCodecContext_pkt_timebase, timeBase);
        }

        AVRational sample_aspect_ratio() {
            return getRational(AVCodecContext_sample_aspect_ratio);
        }

        void sample_aspect_ratio(AVRational ratio) {
            setRational(AVCodecContext_sample_aspect_ratio, ratio);
        }

        int has_b_frames() {
            return getInt(AVCodecContext_has_b_frames);
        }

        int skip_frame() {
            return getInt(AVCodecContext_skip_frame);
        }

        void skip_frame(int discard) {
            setInt(AVCodecContext_skip_frame, discard);
        }

        int lowres() {
            return getInt(AVCodecContext_lowres);
        }

        void lowres(int lowres) {
            setInt(AVCodecContext_lowres, lowres);
        }

        int apply_cropping() {
            return getInt(AVCodecContext_apply_cropping);
        }

        void apply_cropping(int apply) {
            setInt(AVCodecContext_apply_cropping, apply);
        }
    }

    static final class AVFrame extends Struct {

        private AVFrame(MemorySegment pointer) {
            super(pointer, AVFrame_SIZE);
        }

        static AVFrame of(MemorySegment pointer) {
            return isNull(pointer) ? null : new AVFrame(pointer);
        }

        /**
         * @return pointer to the data of a plane, or null.
         */
        MemorySegment data(int plane) {
            return getNullablePointer(AVFrame_data + plane * ADDRESS.byteSize());
        }

        /**
         * @return the first rows of a plane, which may be stored bottom-up.
         */
        Plane plane(int plane, int rows) {
            MemorySegment data = getPointer(AVFrame_data + plane * ADDRESS.byteSize());
            if (isNull(data)) {
                throw new NullPointerException("No data in plane " + plane);
            }
            int linesize = linesize(plane);
            long size = (long) rows * Math.abs(linesize);
            if (linesize >= 0) {
                return new Plane(data.reinterpret(size), 0, linesize);
            }
            // The first row is the last one in memory
            long top = size + linesize;
            return new Plane(MemorySegment.ofAddress(data.address() - top).reinterpret(size), top, linesize);
        }

        int linesize(int plane) {
            return getInt(AVFrame_linesize + plane * (long) Integer.BYTES);
        }

        int width() {
            return getInt(AVFrame_width);
        }

        int height() {
            return getInt(AVFrame_height);
        }

        int nb_samples() {
            return getInt(AVFrame_nb_samples);
        }

        int format() {
            return getInt(AVFrame_format);
        }

        AVRational sample_aspect_ratio() {
            return getRational(AVFrame_sample_aspect_ratio);
        }

        void sample_aspect_ratio(AVRational ratio) {
            setRational(AVFrame_sample_aspect_ratio, ratio);
        }

        long pts() {
            return getLong(AVFrame_pts);
        }

        void pts(long pts) {
            setLong(AVFrame_pts, pts);
        }

        AVRational time_base() {
            return getRational(AVFrame_time_base);
        }

        void time_base(AVRational timeBase) {
            setRational(AVFrame_time_base, timeBase);
        }

        int sample_rate() {
            return getInt(AVFrame_sample_rate);
        }

        AVChannelLayout ch_layout() {
            return new AVChannelLayout(segment().asSlice(AVFrame_ch_layout, AVChannelLayout_SIZE));
        }

        int flags() {
            return getInt(AVFrame_flags);
        }

        int color_range() {
            return getInt(AVFrame_color_range);
        }

        void color_range(int range) {
            setInt(AVFrame_color_range, range);
        }

        int color_primaries() {
            return getInt(AVFrame_color_primaries);
        }

        void color_primaries(int primaries) {
            setInt(AVFrame_color_primaries, primaries);
        }

        int color_trc() {
            return getInt(AVFrame_color_trc);
        }

        void color_trc(int transfer) {
            setInt(AVFrame_color_trc, transfer);
        }

        int colorspace() {
            return getInt(AVFrame_colorspace);
        }

        void colorspace(int space) {
            setInt(AVFrame_colorspace, space);
        }

        long best_effort_timestamp() {
            return getLong(AVFrame_best_effort_timestamp);
        }

        long duration() {
            return getLong(AVFrame_duration);
        }

        int alpha_mode() {
            return getInt(AVFrame_alpha_mode);
        }
    }

    static final class AVFrameSideData extends Struct {

        private AVFrameSideData(MemorySegment pointer) {
            super(pointer, AVFrameSideData_SIZE);
        }

        static AVFrameSideData of(MemorySegment pointer) {
            return isNull(pointer) ? null : new AVFrameSideData(pointer);
        }

        int type() {
            return getInt(AVFrameSideData_type);
        }

        MemorySegment data() {
            return getNullablePointer(AVFrameSideData_data);
        }

        long size() {
            return getLong(AVFrameSideData_size);
        }
    }

    /**
     * A pointer to an AVDictionary, whose fields are not public. The functions that
     * change it update it: a new one points to NULL, an empty dictionary.
     */
    static final class AVDictionary extends Struct {

        AVDictionary() {
            super(MemorySegment.NULL, 0);
        }

        private AVDictionary(MemorySegment pointer) {
            super(pointer, 0);
        }

        static AVDictionary of(MemorySegment pointer) {
            return isNull(pointer) ? null : new AVDictionary(pointer);
        }
    }

    static final class AVDictionaryEntry extends Struct {

        private AVDictionaryEntry(MemorySegment pointer) {
            super(pointer, AVDictionaryEntry_SIZE);
        }

        static AVDictionaryEntry of(MemorySegment pointer) {
            return isNull(pointer) ? null : new AVDictionaryEntry(pointer);
        }

        String key() {
            return getString(AVDictionaryEntry_key);
        }

        String value() {
            return getString(AVDictionaryEntry_value);
        }

        /**
         * @return the value, cut if it has more bytes than these: files may have tags of
         *         many MB, which the memory of this process would not hold.
         */
        String value(int maxBytes) {
            MemorySegment pointer = getPointer(AVDictionaryEntry_value);
            if (isNull(pointer)) {
                return null;
            }
            MemorySegment text = pointer.reinterpret(Long.MAX_VALUE);
            int length = 0;
            while (length < maxBytes && text.get(JAVA_BYTE, length) != 0) {
                length++;
            }
            if (length == maxBytes) {
                // Not in the middle of a character
                while (length > 0 && (text.get(JAVA_BYTE, length) & 0xC0) == 0x80) {
                    length--;
                }
            }
            byte[] bytes = new byte[length];
            MemorySegment.copy(text, JAVA_BYTE, 0, bytes, 0, length);
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    static final class AVIndexEntry extends Struct {

        private AVIndexEntry(MemorySegment pointer) {
            super(pointer, AVIndexEntry_SIZE);
        }

        static AVIndexEntry of(MemorySegment pointer) {
            return isNull(pointer) ? null : new AVIndexEntry(pointer);
        }

        long pos() {
            return getLong(AVIndexEntry_pos);
        }

        long timestamp() {
            return getLong(AVIndexEntry_timestamp);
        }

        /**
         * @return its flags, a bit field of 2 bits.
         */
        int flags() {
            return (getInt(AVIndexEntry_flags_int) >>> AVIndexEntry_flags_shift) & 3;
        }
    }

    /**
     * A filter, whose fields are not used.
     */
    static final class AVFilter extends Struct {

        private AVFilter(MemorySegment pointer) {
            super(pointer, 0);
        }

        static AVFilter of(MemorySegment pointer) {
            return isNull(pointer) ? null : new AVFilter(pointer);
        }
    }

    /**
     * An instance of a filter in a graph, whose fields are not used.
     */
    static final class AVFilterContext extends Struct {

        private AVFilterContext(MemorySegment pointer) {
            super(pointer, 0);
        }

        static AVFilterContext of(MemorySegment pointer) {
            return isNull(pointer) ? null : new AVFilterContext(pointer);
        }
    }

    static final class AVFilterGraph extends Struct {

        private AVFilterGraph(MemorySegment pointer) {
            super(pointer, AVFilterGraph_SIZE);
        }

        static AVFilterGraph of(MemorySegment pointer) {
            return isNull(pointer) ? null : new AVFilterGraph(pointer);
        }

        void nb_threads(int threads) {
            setInt(AVFilterGraph_nb_threads, threads);
        }
    }

    /**
     * A list of the open inputs or outputs of a graph. A new one points to NULL, to
     * be set by {@link FFmpegApi#avfilter_graph_parse2}.
     */
    static final class AVFilterInOut extends Struct {

        AVFilterInOut() {
            super(MemorySegment.NULL, AVFilterInOut_SIZE);
        }

        AVFilterContext filter_ctx() {
            return AVFilterContext.of(getPointer(AVFilterInOut_filter_ctx));
        }

        int pad_idx() {
            return getInt(AVFilterInOut_pad_idx);
        }
    }

    static final class AVBufferSrcParameters extends Struct {

        private AVBufferSrcParameters(MemorySegment pointer) {
            super(pointer, AVBufferSrcParameters_SIZE);
        }

        static AVBufferSrcParameters of(MemorySegment pointer) {
            return isNull(pointer) ? null : new AVBufferSrcParameters(pointer);
        }

        void format(int format) {
            setInt(AVBufferSrcParameters_format, format);
        }

        void time_base(AVRational timeBase) {
            setRational(AVBufferSrcParameters_time_base, timeBase);
        }

        void width(int width) {
            setInt(AVBufferSrcParameters_width, width);
        }

        void height(int height) {
            setInt(AVBufferSrcParameters_height, height);
        }

        void sample_aspect_ratio(AVRational ratio) {
            setRational(AVBufferSrcParameters_sample_aspect_ratio, ratio);
        }

        void frame_rate(AVRational rate) {
            setRational(AVBufferSrcParameters_frame_rate, rate);
        }

        void color_space(int space) {
            setInt(AVBufferSrcParameters_color_space, space);
        }

        void color_range(int range) {
            setInt(AVBufferSrcParameters_color_range, range);
        }

        void alpha_mode(int mode) {
            setInt(AVBufferSrcParameters_alpha_mode, mode);
        }
    }
}
