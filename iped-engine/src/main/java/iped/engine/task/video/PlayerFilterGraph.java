package iped.engine.task.video;

import static iped.engine.task.video.FFmpegApi.av_buffersink_get_frame_flags;
import static iped.engine.task.video.FFmpegApi.av_buffersrc_add_frame_flags;
import static iped.engine.task.video.FFmpegApi.av_dict_free;
import static iped.engine.task.video.FFmpegApi.av_dict_set;
import static iped.engine.task.video.FFmpegApi.avfilter_get_by_name;
import static iped.engine.task.video.FFmpegApi.avfilter_graph_alloc;
import static iped.engine.task.video.FFmpegApi.avfilter_graph_alloc_filter;
import static iped.engine.task.video.FFmpegApi.avfilter_graph_config;
import static iped.engine.task.video.FFmpegApi.avfilter_graph_free;
import static iped.engine.task.video.FFmpegApi.avfilter_graph_parse2;
import static iped.engine.task.video.FFmpegApi.avfilter_init_dict;
import static iped.engine.task.video.FFmpegApi.avfilter_inout_free;
import static iped.engine.task.video.FFmpegApi.avfilter_link;
import static iped.engine.task.video.FFmpegHeaders.AVERROR_EAGAIN;
import static iped.engine.task.video.FFmpegHeaders.AVERROR_EOF;
import static iped.engine.task.video.FFmpegHeaders.AV_BUFFERSRC_FLAG_KEEP_REF;
import static iped.engine.task.video.FFmpegHeaders.AV_BUFFERSRC_FLAG_PUSH;

import java.io.Closeable;
import java.io.IOException;
import java.util.Map;

import iped.engine.task.video.FFmpegApi.AVDictionary;
import iped.engine.task.video.FFmpegApi.AVFilterContext;
import iped.engine.task.video.FFmpegApi.AVFilterGraph;
import iped.engine.task.video.FFmpegApi.AVFilterInOut;
import iped.engine.task.video.FFmpegApi.AVFrame;

/**
 * A chain of FFmpeg filters that the decoded frames of the media player go
 * through, of audio or of video.
 */
final class PlayerFilterGraph implements Closeable {

    private AVFilterGraph graph;
    private final AVFilterContext source;
    private final AVFilterContext sink;

    /**
     * @param video
     *            if the frames are of video, else of audio.
     * @param format
     *            of the frames given: the options of the buffer or abuffer filter.
     * @param filters
     *            the chain, as in the command line of FFmpeg.
     */
    PlayerFilterGraph(boolean video, Map<String, String> format, String filters, int threads) throws IOException {
        graph = avfilter_graph_alloc();
        if (graph == null) {
            throw new IOException("Out of memory");
        }
        boolean ok = false;
        try {
            graph.nb_threads(threads);
            source = create(video ? "buffer" : "abuffer", "in", format);
            sink = create(video ? "buffersink" : "abuffersink", "out", Map.of());
            AVFilterInOut inputs = new AVFilterInOut();
            AVFilterInOut outputs = new AVFilterInOut();
            try {
                FFmpegLibs.check(avfilter_graph_parse2(graph, filters, inputs, outputs));
                FFmpegLibs.check(avfilter_link(source, 0, inputs.filter_ctx(), inputs.pad_idx()));
                FFmpegLibs.check(avfilter_link(outputs.filter_ctx(), outputs.pad_idx(), sink, 0));
            } finally {
                avfilter_inout_free(inputs);
                avfilter_inout_free(outputs);
            }
            FFmpegLibs.check(avfilter_graph_config(graph));
            ok = true;
        } finally {
            if (!ok) {
                close();
            }
        }
    }

    private AVFilterContext create(String filter, String name, Map<String, String> options) throws IOException {
        AVFilterContext context = avfilter_graph_alloc_filter(graph, avfilter_get_by_name(filter), name);
        if (context == null) {
            throw new IOException("Out of memory");
        }
        AVDictionary dictionary = new AVDictionary();
        try {
            for (Map.Entry<String, String> option : options.entrySet()) {
                av_dict_set(dictionary, option.getKey(), option.getValue(), 0);
            }
            FFmpegLibs.check(avfilter_init_dict(context, dictionary));
        } finally {
            av_dict_free(dictionary);
        }
        return context;
    }

    /**
     * Gives a frame to the filters.
     *
     * @param frame
     *            which can be used again after it. Null at the end, to get the
     *            frames that the filters still have: no other frame can be given
     *            then.
     */
    void add(AVFrame frame) throws IOException {
        FFmpegLibs.check(
                av_buffersrc_add_frame_flags(source, frame, AV_BUFFERSRC_FLAG_PUSH | AV_BUFFERSRC_FLAG_KEEP_REF));
    }

    /**
     * Gets a frame from the filters.
     *
     * @return false if there is none until others are given.
     */
    boolean get(AVFrame frame) throws IOException {
        int ret = av_buffersink_get_frame_flags(sink, frame, 0);
        if (ret == AVERROR_EAGAIN || ret == AVERROR_EOF) {
            return false;
        }
        FFmpegLibs.check(ret);
        return true;
    }

    @Override
    public void close() {
        if (graph != null) {
            avfilter_graph_free(graph);
            graph = null;
        }
    }
}
