package iped.parsers.security.detector;

import static iped.parsers.security.PemUtils.PEM_MIME;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import org.apache.commons.io.IOUtils;
import org.apache.tika.detect.Detector;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.mime.MediaType;

import iped.parsers.security.CryptoObjectDecoder;
import iped.parsers.security.CryptoObjectMimeTypes;
import iped.parsers.security.PemUtils;

public class PemDetector implements Detector {

    private static final long serialVersionUID = -7193549296685279420L;

    /**
     * Maximum number of bytes read to detect the type. Larger files are detected by the label of their first object or,
     * if they have more than one object, as PEM files, without decoding all their content.
     */
    public static final int MAX_BYTES_TO_DECODE = 1024 * 1024;

    private static final String BEGIN = "-----BEGIN ";

    private static final String DASHES = "-----";

    private static final String PGP_LABEL_PREFIX = "PGP ";

    /**
     * Types of the labels that identify the content without decoding it, used for objects too large to be decoded.
     */
    private static final Map<String, MediaType> LABEL_TO_TYPE = Map.of( //
            "CERTIFICATE", CryptoObjectMimeTypes.X509_CERT_TYPE, //
            "X509 CERTIFICATE", CryptoObjectMimeTypes.X509_CERT_TYPE, //
            "TRUSTED CERTIFICATE", CryptoObjectMimeTypes.X509_CERT_TYPE, //
            "X509 CRL", CryptoObjectMimeTypes.X509_CRL_TYPE, //
            "CERTIFICATE REQUEST", CryptoObjectMimeTypes.PKCS10_TYPE, //
            "NEW CERTIFICATE REQUEST", CryptoObjectMimeTypes.PKCS10_TYPE, //
            "ENCRYPTED PRIVATE KEY", CryptoObjectMimeTypes.PKCS8_ENCRYPTED_TYPE);

    @Override
    public MediaType detect(InputStream input, Metadata metadata) throws IOException {

        if (input == null || !PemUtils.isPossiblyPem(input, metadata)) {
            return MediaType.OCTET_STREAM;
        }

        // only the start of the file is read, so the memory used does not depend on its size
        byte[] bytes;
        input.mark(MAX_BYTES_TO_DECODE + 1);
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            IOUtils.copyLarge(input, out, 0, MAX_BYTES_TO_DECODE + 1);
            bytes = out.toByteArray();
        } finally {
            input.reset();
        }
        if (bytes.length > MAX_BYTES_TO_DECODE) {
            return detectByLabel(bytes, MAX_BYTES_TO_DECODE);
        }

        try {
            Object result = CryptoObjectDecoder.getInstance().parsePem(new ByteArrayInputStream(bytes));
            if (result == null || result instanceof List) {
                return PEM_MIME;
            }
            MediaType mime = CryptoObjectMimeTypes.getMimetypeFromObject(result);
            return mime.equals(MediaType.OCTET_STREAM) ? PEM_MIME : mime;

        } catch (IOException | RuntimeException ignore) {
            // not a valid PEM armor (e.g. PGP armored data): let other detectors handle it
            return MediaType.OCTET_STREAM;
        }
    }

    /**
     * Detects a file larger than the bytes read: a file with more than one object is a PEM file, and a single object is
     * detected by its label.
     */
    private static MediaType detectByLabel(byte[] bytes, int length) {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new ByteArrayInputStream(bytes, 0, length), StandardCharsets.UTF_8))) {
            String label = null;
            int objects = 0;
            String line;
            while ((line = reader.readLine()) != null) {
                int begin = line.indexOf(BEGIN);
                if (begin >= 0) {
                    if (++objects > 1) {
                        return PEM_MIME;
                    }
                    int end = line.indexOf(DASHES, begin + BEGIN.length());
                    label = end > 0 ? line.substring(begin + BEGIN.length(), end) : null;
                }
            }
            if (label != null && label.startsWith(PGP_LABEL_PREFIX)) {
                // OpenPGP armored data, which is not decoded as PEM: let other detectors handle it
                return MediaType.OCTET_STREAM;
            }
            MediaType type = label != null ? LABEL_TO_TYPE.get(label) : null;
            return type != null ? type : PEM_MIME;

        } catch (IOException e) {
            return PEM_MIME;
        }
    }

}
