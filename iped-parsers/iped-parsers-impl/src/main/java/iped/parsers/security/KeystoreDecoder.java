package iped.parsers.security;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

import org.apache.tika.mime.MediaType;

/**
 * Decodes the structure of Java (JKS and JCEKS) and Bouncy Castle (BKS) keystores.
 * <p>
 * The password of these keystores only protects their integrity and their keys, so the entries and the certificates can
 * be read without it. The formats are decoded here, instead of using {@link java.security.KeyStore}, to have access to
 * the encrypted keys and to avoid the deserialization of Java objects stored in JCEKS keystores.
 */
public class KeystoreDecoder {

    public static final MediaType JKS_MIME = MediaType.application("x-java-keystore");
    public static final MediaType JCEKS_MIME = MediaType.application("x-java-jce-keystore");
    public static final MediaType BKS_MIME = MediaType.application("x-bouncycastle-keystore");

    public static final String FORMAT_JKS = "JKS";
    public static final String FORMAT_JCEKS = "JCEKS";
    public static final String FORMAT_BKS = "BKS";

    /**
     * Number of bytes needed by {@link #detect(byte[])}.
     */
    public static final int DETECTION_LENGTH = 1024;

    private static final int JKS_MAGIC = 0xFEEDFEED;
    private static final int JCEKS_MAGIC = 0xCECECECE;

    private static final int JKS_PRIVATE_KEY = 1;
    private static final int JKS_TRUSTED_CERTIFICATE = 2;
    private static final int JKS_SECRET_KEY = 3;

    private static final int BKS_CERTIFICATE = 1;
    private static final int BKS_KEY = 2;
    private static final int BKS_SECRET = 3;
    private static final int BKS_SEALED = 4;

    private static final int BKS_MAX_SALT_LENGTH = 1024;
    private static final int MAX_ENTRIES = 100000;
    private static final int MAX_CHAIN_LENGTH = 1000;

    public enum EntryType {
        /** Certificate without a key. */
        TRUSTED_CERTIFICATE("trustedCertificate"),
        /** Private key, encrypted with the password of the entry, and its certificate chain. */
        PRIVATE_KEY("privateKey"),
        /** Symmetric key, encrypted with the password of the entry. */
        SECRET_KEY("secretKey"),
        /** Key stored without encryption. */
        KEY("key"),
        /** Key of any kind, encrypted with the password of the entry. */
        SEALED_KEY("sealedKey");

        private final String name;

        private EntryType(String name) {
            this.name = name;
        }

        public String getName() {
            return name;
        }
    }

    public static class Entry {
        public EntryType type;
        public String alias;
        public Date date;
        /** Encoded certificates: the trusted certificate or the certificate chain of the key. */
        public List<byte[]> certificates = new ArrayList<>();
        /** DER encoded EncryptedPrivateKeyInfo of JKS and JCEKS private keys. */
        public byte[] encryptedPrivateKey;
        /** Encoded key of BKS entries stored without encryption. */
        public byte[] key;
        /** Format of the encoded key: PKCS#8, X.509 or RAW. */
        public String keyFormat;
        public String keyAlgorithm;
    }

    public static class Keystore {
        public String format;
        public int version;
        public List<Entry> entries = new ArrayList<>();
        /** True if the keystore is truncated or has entries that could not be decoded. */
        public boolean incomplete;
    }

    private KeystoreDecoder() {
    }

    private static int readInt(byte[] bytes, int offset) {
        return (bytes[offset] & 0xFF) << 24 | (bytes[offset + 1] & 0xFF) << 16 | (bytes[offset + 2] & 0xFF) << 8 | (bytes[offset + 3] & 0xFF);
    }

    /**
     * @param bytes the start of the file
     * @return the format of the keystore, or null if the data is not a supported keystore
     */
    public static String detect(byte[] bytes) {
        if (bytes == null || bytes.length < 12) {
            return null;
        }
        int magic = readInt(bytes, 0);
        int version = readInt(bytes, 4);
        if (magic == JKS_MAGIC || magic == JCEKS_MAGIC) {
            return version == 1 || version == 2 ? (magic == JKS_MAGIC ? FORMAT_JKS : FORMAT_JCEKS) : null;
        }

        // BKS has no magic number: version, salt, iteration count and then the entries or the end marker
        if (magic != 1 && magic != 2) {
            return null;
        }
        int saltLength = version;
        if (saltLength <= 0 || saltLength > BKS_MAX_SALT_LENGTH || bytes.length < 8 + saltLength + 5) {
            return null;
        }
        int pos = 8 + saltLength;
        int iterationCount = readInt(bytes, pos);
        pos += 4;
        if (iterationCount <= 0) {
            return null;
        }
        int entryType = bytes[pos++] & 0xFF;
        if (entryType == 0) {
            // empty keystore
            return FORMAT_BKS;
        }
        if (entryType > BKS_SEALED || bytes.length < pos + 2) {
            return null;
        }
        // alias, creation date and length of the certificate chain of the first entry
        int aliasLength = (bytes[pos] & 0xFF) << 8 | (bytes[pos + 1] & 0xFF);
        pos += 2 + aliasLength;
        if (bytes.length < pos + 12) {
            // the alias is too long to check the entry
            return aliasLength > 0 && bytes.length == DETECTION_LENGTH ? FORMAT_BKS : null;
        }
        int chainLength = readInt(bytes, pos + 8);
        return chainLength >= 0 && chainLength <= MAX_CHAIN_LENGTH ? FORMAT_BKS : null;
    }

    public static MediaType getMediaType(String format) {
        if (FORMAT_JKS.equals(format)) {
            return JKS_MIME;
        } else if (FORMAT_JCEKS.equals(format)) {
            return JCEKS_MIME;
        } else if (FORMAT_BKS.equals(format)) {
            return BKS_MIME;
        }
        return null;
    }

    /**
     * @return the decoded keystore, or null if the data is not a supported keystore
     */
    public static Keystore decode(byte[] bytes) {
        String format = detect(bytes);
        if (format == null) {
            return null;
        }
        Keystore keystore = new Keystore();
        keystore.format = format;
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            if (FORMAT_BKS.equals(format)) {
                decodeBks(in, keystore);
            } else {
                decodeJks(in, keystore);
            }
        } catch (IOException | RuntimeException e) {
            // truncated or corrupted: keeps the entries already decoded
            keystore.incomplete = true;
        }
        return keystore;
    }

    private static byte[] readBytes(DataInputStream in) throws IOException {
        int length = in.readInt();
        if (length < 0 || length > in.available()) {
            throw new IOException("Invalid length: " + length);
        }
        byte[] data = new byte[length];
        in.readFully(data);
        return data;
    }

    private static void decodeJks(DataInputStream in, Keystore keystore) throws IOException {
        in.readInt();
        keystore.version = in.readInt();
        int count = in.readInt();
        if (count < 0 || count > MAX_ENTRIES) {
            throw new IOException("Invalid number of entries: " + count);
        }
        for (int i = 0; i < count; i++) {
            int tag = in.readInt();
            Entry entry = new Entry();
            entry.alias = in.readUTF();
            entry.date = new Date(in.readLong());
            if (tag == JKS_PRIVATE_KEY) {
                entry.type = EntryType.PRIVATE_KEY;
                entry.encryptedPrivateKey = readBytes(in);
                // added before the chain, as the key is valid even if the chain is not
                keystore.entries.add(entry);
                int chainLength = in.readInt();
                if (chainLength < 0 || chainLength > MAX_CHAIN_LENGTH) {
                    throw new IOException("Invalid chain length: " + chainLength);
                }
                for (int j = 0; j < chainLength; j++) {
                    entry.certificates.add(readJksCertificate(in, keystore.version));
                }
            } else if (tag == JKS_TRUSTED_CERTIFICATE) {
                entry.type = EntryType.TRUSTED_CERTIFICATE;
                entry.certificates.add(readJksCertificate(in, keystore.version));
                keystore.entries.add(entry);
            } else if (tag == JKS_SECRET_KEY) {
                // a serialized Java object, which has no length and is not deserialized: the next entries are lost
                entry.type = EntryType.SECRET_KEY;
                keystore.entries.add(entry);
                keystore.incomplete = i < count - 1;
                return;
            } else {
                throw new IOException("Unknown entry type: " + tag);
            }
        }
    }

    private static byte[] readJksCertificate(DataInputStream in, int version) throws IOException {
        if (version == 2) {
            // certificate type, like X.509
            in.readUTF();
        }
        return readBytes(in);
    }

    private static void decodeBks(DataInputStream in, Keystore keystore) throws IOException {
        keystore.version = in.readInt();
        // salt and iteration count of the integrity check
        readBytes(in);
        in.readInt();

        int type = in.read();
        while (type > 0) {
            if (keystore.entries.size() >= MAX_ENTRIES) {
                throw new IOException("Too many entries");
            }
            Entry entry = new Entry();
            entry.alias = in.readUTF();
            entry.date = new Date(in.readLong());
            int chainLength = in.readInt();
            if (chainLength < 0 || chainLength > MAX_CHAIN_LENGTH) {
                throw new IOException("Invalid chain length: " + chainLength);
            }
            for (int i = 0; i < chainLength; i++) {
                entry.certificates.add(readBksCertificate(in));
            }
            switch (type) {
                case BKS_CERTIFICATE:
                    entry.type = EntryType.TRUSTED_CERTIFICATE;
                    entry.certificates.add(readBksCertificate(in));
                    break;
                case BKS_KEY:
                    entry.type = EntryType.KEY;
                    // 0 = private, 1 = public, 2 = secret
                    in.read();
                    entry.keyFormat = in.readUTF();
                    entry.keyAlgorithm = in.readUTF();
                    entry.key = readBytes(in);
                    break;
                case BKS_SECRET:
                case BKS_SEALED:
                    // key encrypted with the password of the entry, in a format specific to BKS
                    entry.type = EntryType.SEALED_KEY;
                    readBytes(in);
                    break;
                default:
                    throw new IOException("Unknown entry type: " + type);
            }
            keystore.entries.add(entry);
            type = in.read();
        }
        // -1 if the end marker is missing
        keystore.incomplete = type != 0;
    }

    private static byte[] readBksCertificate(DataInputStream in) throws IOException {
        // certificate type, like X.509
        in.readUTF();
        return readBytes(in);
    }

}
