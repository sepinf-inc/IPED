package iped.parsers.security.detector;

import java.io.IOException;
import java.io.InputStream;

import org.apache.commons.io.IOUtils;
import org.apache.tika.detect.Detector;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.mime.MediaType;

import iped.parsers.security.KeystoreDecoder;

/**
 * Detects Java (JKS and JCEKS) and Bouncy Castle (BKS) keystores.
 */
public class KeystoreDetector implements Detector {

    private static final long serialVersionUID = 1L;

    @Override
    public MediaType detect(InputStream input, Metadata metadata) throws IOException {
        if (input == null) {
            return MediaType.OCTET_STREAM;
        }
        byte[] header = new byte[KeystoreDecoder.DETECTION_LENGTH];
        input.mark(header.length);
        int read;
        try {
            read = IOUtils.read(input, header);
        } finally {
            input.reset();
        }
        if (read < header.length) {
            byte[] bytes = new byte[read];
            System.arraycopy(header, 0, bytes, 0, read);
            header = bytes;
        }
        MediaType type = KeystoreDecoder.getMediaType(KeystoreDecoder.detect(header));
        return type != null ? type : MediaType.OCTET_STREAM;
    }

}
