package iped.engine.tika;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;

import org.apache.tika.annotation.TikaComponent;
import org.apache.tika.detect.EncodingResult;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;

import iped.parsers.util.Util;

@TikaComponent(name = "iped-html-encoding-detector", spi = false)
public class HtmlEncodingDetector extends org.apache.tika.detect.html.HtmlEncodingDetector {

    private static final long serialVersionUID = 1L;

    private static String utf8Header = "<?xml version=\"1.0\" encoding=\"utf-8\"?>";

    @Override
    public List<EncodingResult> detect(TikaInputStream input, Metadata metadata, ParseContext context)
            throws IOException {
        if (input == null) {
            return Collections.emptyList();
        }
        String knownEncoding = metadata.get(Util.KNOWN_CONTENT_ENCODING);
        if (knownEncoding != null) {
            return declared(Charset.forName(knownEncoding));
        }

        byte[] header = new byte[1024];
        int read = 0, len = 0;
        input.mark(header.length);
        try {
            while (len < header.length && (read = input.read(header, len, header.length - len)) != -1) {
                len += read;
            }
        } finally {
            input.reset();
        }

        if (len > 3 && header[0] == (byte) 0xEF && header[1] == (byte) 0xBB && header[2] == (byte) 0xBF) {
            String str = new String(header, 3, len - 3, StandardCharsets.UTF_8);
            if (str.startsWith(utf8Header)) {
                return declared(StandardCharsets.UTF_8);
            }
        }
        return super.detect(input, metadata, context);
    }

    private static List<EncodingResult> declared(Charset charset) {
        return Collections.singletonList(
                new EncodingResult(charset, 1f, charset.name(), EncodingResult.ResultType.DECLARATIVE));
    }

}
