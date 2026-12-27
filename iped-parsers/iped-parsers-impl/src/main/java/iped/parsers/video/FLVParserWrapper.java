package iped.parsers.video;

import java.io.IOException;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import org.apache.commons.lang3.StringUtils;
import org.apache.tika.annotation.TikaComponent;
import org.apache.tika.exception.TikaException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.AbstractParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.video.FLVParser;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import iped.properties.ExtraProperties;

/**
 * Runs the FLV parser of Tika and is used instead of it for two reasons:
 * <ul>
 * <li>the "flv:" prefix of its keys is replaced by the one of the video
 * properties ("video:height" and not "video:flv:height");</li>
 * <li>its errors become a warning of the item. The parser of Tika throws on a
 * truncated file, which is common in carved videos, and a carved item with a
 * parsing error may be taken as corrupted and left out of the case.</li>
 * </ul>
 */
@TikaComponent(name = "iped-flv-parser-wrapper", spi = false)
public class FLVParserWrapper extends AbstractParser {

    /**
     * 
     */
    private static final long serialVersionUID = 1L;

    // prefix of the keys of the Tika parser, replaced by the one of the video properties
    private static final String FLV_PREFIX = "flv:";

    private FLVParser parser = new FLVParser();

    @Override
    public Set<MediaType> getSupportedTypes(ParseContext context) {
        return parser.getSupportedTypes(context);
    }

    @Override
    public void parse(TikaInputStream stream, ContentHandler handler, Metadata metadata, ParseContext context)
            throws IOException, SAXException, TikaException {

        Set<String> prevKeys = new HashSet<String>();
        Collections.addAll(prevKeys, metadata.names());

        Exception e = null;
        try {
            parser.parse(stream, handler, metadata, context);

        } catch (TikaException | IOException e1) {
            e = e1;

        } finally {
            String[] keys = metadata.names();
            for (String key : keys) {
                if (prevKeys.contains(key))
                    continue;
                String[] values = metadata.getValues(key);
                metadata.remove(key);
                for (String val : values)
                    metadata.add(ExtraProperties.VIDEO_META_PREFIX + StringUtils.removeStart(key, FLV_PREFIX), val);
            }
            if (e != null)
                metadata.add(TikaCoreProperties.TIKA_META_EXCEPTION_WARNING, e.toString());
        }

    }

}
