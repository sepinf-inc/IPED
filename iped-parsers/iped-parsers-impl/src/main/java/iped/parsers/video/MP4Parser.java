package iped.parsers.video;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;

import org.apache.tika.annotation.TikaComponent;
import org.apache.tika.exception.TikaException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.video.SeekableSubtitles;
import org.apache.tika.parser.video.SubtitleTracks;
import org.apache.tika.sax.BodyContentHandler;
import org.apache.tika.sax.EmbeddedContentHandler;
import org.apache.tika.sax.XHTMLContentHandler;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import iped.data.IItemReader;
import iped.io.SeekableInputStream;
import iped.utils.SeekableByteChannelImpl;
import iped.utils.SeekableFileInputStream;

/**
 * The MP4 and QuickTime parser of Tika, without reading the media data, most of
 * the size of a video. Tika skips it, but a TikaInputStream skips by reading, so
 * each video would be read to its end, also decompressing it in some disk
 * images. This one gives Tika the video with zeros in the place of its media
 * data, which is skipped by seeking. The subtitles, which are media data, are
 * read by seeking too: Tika looks for them only in videos that are files, or
 * small.
 */
@TikaComponent(name = "iped-mp4-parser", spi = false)
public class MP4Parser extends org.apache.tika.parser.mp4.MP4Parser {

    private static final long serialVersionUID = 1L;

    @Override
    public void parse(TikaInputStream tis, ContentHandler handler, Metadata metadata, ParseContext context)
            throws IOException, SAXException, TikaException {

        try (SeekableInputStream video = getVideo(tis, metadata, context)) {
            if (video == null) {
                super.parse(tis, handler, metadata, context);
                return;
            }
            XHTMLContentHandler xhtml = new XHTMLContentHandler(handler, metadata, context);
            xhtml.startDocument();
            SubtitleTracks subtitles = null;
            if (isExtractSubtitles()) {
                subtitles = SeekableSubtitles.readMp4(new SeekableByteChannelImpl(video), metadata, context,
                        isExtractClosedCaptions(), getVideoCaptionScan());
                video.seek(0);
            }
            Metadata length = new Metadata();
            length.set(HttpHeaders.CONTENT_LENGTH, Long.toString(video.size()));
            try (TikaInputStream boxes = TikaInputStream.get(new NoMediaDataStream(video), length)) {
                super.parse(boxes, new EmbeddedContentHandler(new BodyContentHandler(xhtml)), metadata, context);
            }
            if (subtitles != null) {
                subtitles.emit(xhtml);
            }
            xhtml.endDocument();
        }
    }

    /**
     * @return a stream of the video that seeks: the file, if it is one, else the
     *         stream of the item being parsed. Null if there is none, or if the
     *         video is in memory, where nothing is gained.
     */
    private static SeekableInputStream getVideo(TikaInputStream tis, Metadata metadata, ParseContext context)
            throws IOException {
        if (tis.hasFile()) {
            return new SeekableFileInputStream(tis.getFile());
        }
        if (tis.hasReliableLength()) {
            return null;
        }
        // The item, not a stream embedded in it parsed with its context: the
        // metadata given is that of the item
        IItemReader item = context.get(IItemReader.class);
        if (item != null && item.getMetadata() == metadata) {
            return item.getSeekableInputStream();
        }
        return null;
    }

    /**
     * A video with zeros in the place of its media data, the content of the mdat
     * boxes, which is not read from it. Closing it does not close the video.
     */
    private static class NoMediaDataStream extends InputStream {

        private static final int MDAT = 0x6d646174;

        // The media data of smaller boxes is read: it is in the buffer, or almost
        private static final int BUFFER_SIZE = 1 << 16;

        private final SeekableInputStream video;
        private final long size;
        private InputStream in;
        private long position;

        // Of the current box of the top level: where its media data starts, which is
        // its end if it has none to skip, and where the next box starts
        private long mediaData;
        private long nextBox;

        NoMediaDataStream(SeekableInputStream video) throws IOException {
            this.video = video;
            this.size = video.size();
            this.in = new BufferedInputStream(video, BUFFER_SIZE);
        }

        @Override
        public int read() throws IOException {
            byte[] b = new byte[1];
            return read(b, 0, 1) < 0 ? -1 : b[0] & 0xff;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) {
                return 0;
            }
            if (position >= size) {
                return -1;
            }
            if (position == nextBox) {
                startBox();
            }
            int read;
            if (position < mediaData) {
                read = in.read(b, off, (int) Math.min(len, mediaData - position));
            } else {
                read = (int) Math.min(len, Math.min(nextBox, size) - position);
                Arrays.fill(b, off, off + read, (byte) 0);
            }
            if (read > 0) {
                position += read;
            }
            return read;
        }

        private void startBox() throws IOException {
            if (mediaData < nextBox) {
                // After media data that was not read
                video.seek(position);
                in = new BufferedInputStream(video, BUFFER_SIZE);
            }
            in.mark(16);
            ByteBuffer header = ByteBuffer.wrap(in.readNBytes(16));
            in.reset();

            int headerSize = 8;
            long boxSize = header.limit() < headerSize ? 0 : Integer.toUnsignedLong(header.getInt(0));
            if (boxSize == 1) {
                headerSize = 16;
                boxSize = header.limit() < headerSize ? 0 : header.getLong(8);
            }
            if (boxSize < headerSize || boxSize > Long.MAX_VALUE - position) {
                // Not a box, where Tika stops: nothing else is skipped
                mediaData = nextBox = Long.MAX_VALUE;
                return;
            }
            nextBox = position + boxSize;
            boolean skip = header.getInt(4) == MDAT && boxSize > BUFFER_SIZE;
            mediaData = skip ? position + headerSize : nextBox;
        }
    }
}
