package org.apache.tika.parser.video;

import java.io.IOException;
import java.nio.channels.SeekableByteChannel;

import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;

/**
 * Reads the subtitles and closed captions of a video with the classes of Tika,
 * from any channel that seeks: Tika takes them from a TikaInputStream, which
 * would have to be copied to a file.
 * <p>
 * This class is in a package of Tika because {@link Mp4SubtitleExtractor} is
 * only visible there.
 */
public final class SeekableSubtitles {

    private SeekableSubtitles() {
    }

    /**
     * Does what {@link SubtitleTracks#readMp4} does.
     *
     * @param video
     *            an MP4 or MOV video, which is not closed.
     */
    public static SubtitleTracks readMp4(SeekableByteChannel video, Metadata metadata, ParseContext context,
            boolean closedCaptions, VideoCaptionScan captionScan) {
        SubtitleTracks tracks = new SubtitleTracks(metadata, context);
        try {
            Mp4SubtitleExtractor.extract(video, tracks, new Mp4SubtitleExtractor.Captions(closedCaptions,
                    closedCaptions ? captionScan : VideoCaptionScan.NONE));
        } catch (IOException e) {
            tracks.damaged(e);
        }
        return tracks;
    }
}
