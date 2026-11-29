package iped.parsers.security.detector;

import static iped.parsers.security.PemUtils.PEM_MIME;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;

import org.apache.tika.detect.Detector;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.mime.MediaType;

import iped.parsers.security.CryptoObjectDecoder;
import iped.parsers.security.CryptoObjectMimeTypes;
import iped.parsers.security.PemUtils;

public class PemDetector implements Detector {

    private static final long serialVersionUID = -7193549296685279420L;

    @Override
    public MediaType detect(InputStream input, Metadata metadata) throws IOException {

        if (PemUtils.isPossiblyPem(input, metadata)) {

            TikaInputStream tis = TikaInputStream.cast(input);
            if (tis == null) {
                return PEM_MIME;
            }

            // the whole object is decoded in memory, so its size must be known and limited
            if (!tis.hasLength() || tis.getLength() > CryptoObjectDecoder.MAX_OBJECT_SIZE) {
                return PEM_MIME;
            }

            tis.mark((int) tis.getLength() + 1);
            try {
                Object result = CryptoObjectDecoder.getInstance().parsePem(tis);

                if (result != null) {

                    if (result instanceof List) {
                        return PEM_MIME;
                    } else {
                        MediaType mime = CryptoObjectMimeTypes.getMimetypeFromObject(result);
                        if (mime.equals(MediaType.OCTET_STREAM)) {
                            return PEM_MIME;
                        }
                        return mime;
                    }
                } else {
                    return PEM_MIME;
                }
            } catch (IOException | RuntimeException ignore) {
                // not a valid PEM armor (e.g. PGP armored data): let other detectors handle it
            } finally {
                tis.reset();
            }
        }

        return MediaType.OCTET_STREAM;
    }

}
