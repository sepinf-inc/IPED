/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package iped.parsers.compress;

import static org.apache.tika.metadata.HttpHeaders.CONTENT_TYPE;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;

import org.apache.commons.compress.PasswordRequiredException;
import org.apache.commons.compress.archivers.ArchiveEntry;
import org.apache.commons.compress.archivers.ArchiveException;
import org.apache.commons.compress.archivers.ArchiveInputStream;
import org.apache.commons.compress.archivers.ArchiveStreamFactory;
import org.apache.commons.compress.archivers.StreamingNotSupportedException;
import org.apache.commons.compress.archivers.ar.ArArchiveInputStream;
import org.apache.commons.compress.archivers.arj.ArjArchiveInputStream;
import org.apache.commons.compress.archivers.cpio.CpioArchiveInputStream;
import org.apache.commons.compress.archivers.dump.DumpArchiveInputStream;
import org.apache.commons.compress.archivers.jar.JarArchiveInputStream;
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry;
import org.apache.commons.compress.archivers.sevenz.SevenZFile;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.zip.UnsupportedZipFeatureException;
import org.apache.commons.compress.archivers.zip.UnsupportedZipFeatureException.Feature;
import org.apache.commons.compress.archivers.zip.X000A_NTFS;
import org.apache.commons.compress.archivers.zip.X5455_ExtendedTimestamp;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry.NameSource;
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream;
import org.apache.commons.compress.archivers.zip.ZipExtraField;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.apache.commons.compress.utils.IOUtils;
import org.apache.commons.io.input.CloseShieldInputStream;
import org.apache.tika.annotation.TikaComponent;
import org.apache.tika.detect.EncodingDetector;
import org.apache.tika.detect.EncodingResult;
import org.apache.tika.exception.EncryptedDocumentException;
import org.apache.tika.exception.TikaException;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.extractor.EmbeddedDocumentUtil;
import org.apache.tika.io.TemporaryResources;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.Property;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.metadata.Zip;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.AbstractParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.XHTMLContentHandler;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import iped.io.IStreamSource;
import iped.parsers.util.EmbeddedDocuments;
import iped.parsers.util.MetadataUtil;
import iped.parsers.util.Util;
import iped.properties.ExtraProperties;

/**
 * Parser for various packaging formats. Package entries will be written to the
 * XHTML event stream as &lt;div class="package-entry"&gt; elements that contain
 * the (optional) entry name as a &lt;h1&gt; element and the full structured
 * body content of the parsed entry.
 * 
 * @author Nassif (better handling of encrypted zips and processing of XPS and
 *         generic OOXML)
 */
@TikaComponent(name = "iped-package-parser", spi = false)
public class PackageParser extends AbstractParser {

    /** Serial version UID */
    private static final long serialVersionUID = -5331043266963888708L;

    private static final MediaType ZIP = MediaType.APPLICATION_ZIP;
    private static final MediaType JAR = MediaType.application("java-archive"); //$NON-NLS-1$
    private static final MediaType AR = MediaType.application("x-archive"); //$NON-NLS-1$
    private static final MediaType CPIO = MediaType.application("x-cpio"); //$NON-NLS-1$
    private static final MediaType DUMP = MediaType.application("x-tika-unix-dump"); //$NON-NLS-1$
    private static final MediaType TAR = MediaType.application("x-tar"); //$NON-NLS-1$
    private static final MediaType SEVENZ = MediaType.application("x-7z-compressed"); //$NON-NLS-1$
    private static final MediaType ARJ = MediaType.application("x-arj"); //$NON-NLS-1$
    private static final MediaType OOXML = MediaType.application("x-tika-ooxml"); //$NON-NLS-1$

    public static final Set<MediaType> SUPPORTED_TYPES = MediaType.set(ZIP, JAR, AR, CPIO, DUMP, TAR, SEVENZ, ARJ,
            OOXML);

    /** charset of the names of zip entries when nothing else tells it: the one of DOS in Western Europe */
    private static final Charset FALLBACK_CHARSET = Charset.forName("Cp850");

    /** how many names are reported in each of the integrity properties of a zip */
    private static final int MAX_INTEGRITY_NAMES = 100;

    static {
        // The properties set by this parser keep their names in the archive and in
        // its entries, whatever their types are. The other ones of the zip format,
        // set by Tika in other items (e.g. by the detector), stay as they were.
        for (Property property : new Property[] { Zip.COMMENT, Zip.UNIX_MODE, Zip.ENCRYPTED, Zip.DUPLICATE_ENTRY_NAMES,
                Zip.LOCAL_HEADER_ONLY_ENTRIES, Zip.CENTRAL_DIRECTORY_ONLY_ENTRIES }) {
            MetadataUtil.addCustomMetadataPrefix(property.getName());
        }
    }

    static MediaType getMediaType(ArchiveInputStream stream) {
        if (stream instanceof JarArchiveInputStream) {
            return JAR;
        } else if (stream instanceof ZipArchiveInputStream) {
            return ZIP;
        } else if (stream instanceof ArArchiveInputStream) {
            return AR;
        } else if (stream instanceof CpioArchiveInputStream) {
            return CPIO;
        } else if (stream instanceof DumpArchiveInputStream) {
            return DUMP;
        } else if (stream instanceof TarArchiveInputStream) {
            return TAR;
        } else if (stream instanceof SevenZWrapper) {
            return SEVENZ;
        } else if (stream instanceof ArjArchiveInputStream) {
            return ARJ;
        } else {
            return MediaType.OCTET_STREAM;
        }
    }

    static boolean isZipArchive(MediaType type) {
        return type.equals(ZIP) || type.equals(JAR);
    }

    public Set<MediaType> getSupportedTypes(ParseContext context) {
        return SUPPORTED_TYPES;
    }

    public void parse(TikaInputStream stream, ContentHandler handler, Metadata metadata, ParseContext context)
            throws IOException, SAXException, TikaException {

        stream.mark(1 << 24);

        TemporaryResources tmp = new TemporaryResources();
        ArchiveInputStream ais = null;
        String encoding = null;
        try {
            ArchiveStreamFactory factory = context.get(ArchiveStreamFactory.class, new ArchiveStreamFactory());
            encoding = factory.getEntryEncoding();
            // At the end we want to close the archive stream to release
            // any associated resources, but the underlying document stream
            // should not be closed
            ais = factory.createArchiveInputStream(new CloseShieldInputStream(stream));

        } catch (StreamingNotSupportedException sne) {
            // Most archive formats work on streams, but a few need files
            if (sne.getFormat().equals(ArchiveStreamFactory.SEVEN_Z)) {
                // Rework as a file, and wrap
                stream.reset();
                // Pending a fix for COMPRESS-269, this bit is a little nasty
                try {
                    ais = new SevenZWrapper(new SevenZFile(stream.getFile()));
                } catch (PasswordRequiredException e) {
                    throw new EncryptedDocumentException(e);
                }

            } else {
                tmp.close();
                throw new TikaException("Unknown non-streaming format " + sne.getFormat(), sne);
            }
        } catch (ArchiveException e) {
            tmp.close();
            throw new TikaException("Unable to unpack document stream", e);
        }

        MediaType type = getMediaType(ais);
        if (!type.equals(MediaType.OCTET_STREAM) && metadata.get(HttpHeaders.CONTENT_TYPE) == null) {
            metadata.set(CONTENT_TYPE, type.toString());
        }

        // Use the delegate parser to parse the contained document
        EmbeddedDocumentExtractor extractor = EmbeddedDocumentUtil.getEmbeddedDocumentExtractor(context);

        XHTMLContentHandler xhtml = new XHTMLContentHandler(handler, metadata);
        xhtml.startDocument();

        String nameKey = metadata.get(TikaCoreProperties.RESOURCE_NAME_KEY);
        boolean isCarved = nameKey != null ? nameKey.startsWith("Carved") : false;
        boolean isZip = ais instanceof ZipArchiveInputStream;
        Archive archive = new Archive(context, extractor, xhtml, isCarved, encoding);
        try {
            if (isZip) {
                // read before the entries, to complete them with what only the central directory has
                archive.openDirectory(stream);
            }
            try {
                ArchiveEntry entry = ais.getNextEntry();
                while (entry != null) {
                    EntryInputStreamFactory factory = getEISFactory(ais, entry);
                    handleEntry(factory, entry, archive);
                    entry = ais.getNextEntry();
                }
                archive.allLocalEntriesRead = true;

            } catch (IOException e) {
                if (!isZip) {
                    throw e;
                }
                // The entries of a zip can not always be read in sequence: the size of an entry may
                // only be known after its data, which can not be found if it is encrypted or not
                // compressed. The central directory, if there is one, tells where the others are.
                boolean descriptor = e instanceof UnsupportedZipFeatureException
                        && ((UnsupportedZipFeatureException) e).getFeature() == Feature.DATA_DESCRIPTOR;
                try {
                    parseRemainingEntries(stream, archive, tmp, descriptor);
                } catch (IOException | TikaException e2) {
                    if (descriptor) {
                        throw e2;
                    }
                    e.addSuppressed(e2);
                }
                if (!descriptor) {
                    throw e;
                }
            }
            // entries listed in the central directory that the sequential reading did not find
            parseEntriesNotRead(archive);

        } catch (UnsupportedZipFeatureException zfe) {
            // If it's an encrypted document of unknown password, report as such
            if (zfe.getFeature() == Feature.ENCRYPTION) {
                throw new EncryptedDocumentException(zfe);
            }
            throw new TikaException("UnsupportedZipFeature", zfe);

        } catch (PasswordRequiredException pre) {
            throw new EncryptedDocumentException(pre);

        } catch (IOException e) {
            if (e.getMessage() != null && e.getMessage().contains("Unexpected record signature")) {
                metadata.add(TikaCoreProperties.TIKA_META_EXCEPTION_WARNING, e.toString());
            } else
                throw e;

        } finally {
            IOUtils.closeQuietly(ais);
            IOUtils.closeQuietly(archive.directory);
            tmp.close();
            archive.setIntegrityMetadata(metadata);
            xhtml.endDocument();

            if (archive.encrypted)
                throw new EncryptedDocumentException();
        }
    }

    /** What is known about the archive while its entries are read. */
    private static class Archive {

        final ParseContext context;
        final EmbeddedDocumentExtractor extractor;
        final XHTMLContentHandler xhtml;
        final boolean isCarved;
        /** charset of the names of the entries, when the archive does not tell it */
        final String encoding;
        final EntryNames names;
        /** an entry could not be read without a password */
        boolean encrypted;
        /** folders already sent to the extractor */
        final Set<String> folders = new HashSet<>();
        /** how many zip entries were read in sequence */
        int localEntriesRead;
        /** the zip entries read in sequence, kept only while the central directory may still be read from a copy of the content */
        final List<ZipArchiveEntry> localEntries = new ArrayList<>();
        /** names of the zip entries, as the library decodes them */
        private final Set<String> entryNames = new HashSet<>();
        private final Set<String> duplicateNames = new LinkedHashSet<>();
        /** the sequential reading reached the end of the entries */
        boolean allLocalEntriesRead;
        /** the sequential reading stopped and the entries are being read in another way */
        boolean secondReading;
        /** central directory of the zip, null if it was not read */
        CentralDirectory directory;
        /** the zip has no central directory that can be read */
        boolean noDirectory;
        /** entries read in sequence that the central directory does not list */
        final List<String> localOnly = new ArrayList<>();
        /** entries of the central directory that the sequential reading did not find */
        final List<String> centralOnly = new ArrayList<>();

        /**
         * Reads the central directory, if the content can be read at any position: from
         * its file or from the source of the item.
         */
        void openDirectory(TikaInputStream stream) {
            SeekableByteChannel channel = null;
            try {
                ZipFile.Builder builder = ZipFile.builder();
                if (stream.hasFile()) {
                    builder.setPath(stream.getPath());
                } else {
                    IStreamSource source = context.get(IStreamSource.class);
                    if (source == null) {
                        return;
                    }
                    channel = source.getSeekableByteChannel();
                    builder.setSeekableByteChannel(channel);
                }
                setDirectory(CentralDirectory.open(builder, encoding));

            } catch (IOException | RuntimeException e) {
                // no central directory, as in most of the carved zips
                IOUtils.closeQuietly(channel);
                noDirectory = true;
            }
        }

        Archive(ParseContext context, EmbeddedDocumentExtractor extractor, XHTMLContentHandler xhtml, boolean isCarved, String encoding) {
            this.context = context;
            this.extractor = extractor;
            this.xhtml = xhtml;
            this.isCarved = isCarved;
            this.encoding = encoding;
            this.names = new EntryNames(context, encoding);
        }

        /**
         * Reports what the two lists of entries of a zip do not agree about: an entry
         * the tools that follow the central directory do not show, one they show but
         * that has no data where it should, or a name used more than once.
         */
        void addEntry(ZipArchiveEntry entry, boolean readInSequence) {
            if (!entryNames.add(entry.getName())) {
                duplicateNames.add(entry.getName());
            }
            if (readInSequence) {
                localEntriesRead++;
                if (directory == null && !noDirectory) {
                    localEntries.add(entry);
                }
            }
        }

        void setDirectory(CentralDirectory directory) {
            this.directory = directory;
            names.setSample(directory);
            // by the name they have in the case, to find the entry of the folder of a file
            for (ZipArchiveEntry entry : directory.entries) {
                if (entry.isDirectory()) {
                    String name = names.decode(entry);
                    if (name.endsWith("/")) {
                        directory.folders.putIfAbsent(name.substring(0, name.length() - 1), entry);
                    }
                }
            }
        }

        void setIntegrityMetadata(Metadata metadata) {
            addNames(metadata, Zip.DUPLICATE_ENTRY_NAMES, duplicateNames);
            if (directory != null && allLocalEntriesRead) {
                addNames(metadata, Zip.LOCAL_HEADER_ONLY_ENTRIES, localOnly);
                addNames(metadata, Zip.CENTRAL_DIRECTORY_ONLY_ENTRIES, centralOnly);
            }
        }

        private static void addNames(Metadata metadata, Property property, Collection<String> names) {
            int count = 0;
            for (String name : names) {
                if (count++ == MAX_INTEGRITY_NAMES) {
                    break;
                }
                metadata.add(property, name);
            }
        }
    }

    /** The list of entries at the end of a zip, when the file can be read at any position. */
    private static class CentralDirectory implements Closeable {

        final ZipFile zipFile;
        final List<ZipArchiveEntry> entries = new ArrayList<>();
        private final Map<Long, ZipArchiveEntry> byOffset = new HashMap<>();
        /** the first entry of each name, as the library decodes it */
        private final Map<String, ZipArchiveEntry> byName = new HashMap<>();
        /** the other entries of the names that have more than one, in the order of the file */
        private final Map<String, ArrayDeque<ZipArchiveEntry>> sameName = new HashMap<>();
        /** entries of folders, by the name of the folder */
        final Map<String, ZipArchiveEntry> folders = new HashMap<>();
        /** entries already sent to the extractor, or matched to one that was */
        private final Set<ZipArchiveEntry> read = Collections.newSetFromMap(new IdentityHashMap<>());

        private CentralDirectory(ZipFile zipFile) {
            this.zipFile = zipFile;
            Enumeration<ZipArchiveEntry> e = zipFile.getEntriesInPhysicalOrder();
            while (e.hasMoreElements()) {
                ZipArchiveEntry entry = e.nextElement();
                entries.add(entry);
                byOffset.putIfAbsent(entry.getLocalHeaderOffset(), entry);
                if (byName.putIfAbsent(entry.getName(), entry) != null) {
                    sameName.computeIfAbsent(entry.getName(), k -> new ArrayDeque<>()).add(entry);
                }
            }
        }

        static CentralDirectory open(ZipFile.Builder builder, String encoding) throws IOException {
            if (encoding != null) {
                builder.setCharset(encoding);
            }
            // the local headers are read with the entries, in sequence
            return new CentralDirectory(builder.setUseUnicodeExtraFields(true).setIgnoreLocalFileHeader(true).get());
        }

        /**
         * @return the entry of the central directory for an entry read in sequence, or
         *         null. The position of the entry in the file tells which one it is. The
         *         name is used when the positions of the central directory are not the
         *         ones of the file, as in a zip with other data before it.
         */
        ZipArchiveEntry match(ZipArchiveEntry local) {
            ZipArchiveEntry entry = byOffset.get(local.getLocalHeaderOffset());
            if (entry == null || !read.add(entry)) {
                entry = next(local.getName());
                if (entry != null) {
                    read.add(entry);
                }
            }
            return entry;
        }

        /** @return the first entry with this name not read yet, or null */
        private ZipArchiveEntry next(String name) {
            ZipArchiveEntry entry = byName.get(name);
            if (entry == null || !read.contains(entry)) {
                return entry;
            }
            ArrayDeque<ZipArchiveEntry> others = sameName.get(name);
            if (others == null) {
                return null;
            }
            while (!others.isEmpty() && read.contains(others.peek())) {
                others.poll();
            }
            return others.peek();
        }

        /** @return the entry of a folder not read yet, or null */
        ZipArchiveEntry peekFolder(String name) {
            ZipArchiveEntry entry = folders.get(name);
            return entry != null && !read.contains(entry) ? entry : null;
        }

        @Override
        public void close() throws IOException {
            zipFile.close();
        }
    }

    /**
     * Decodes the names of the entries of a zip. The format only tells when a name
     * is UTF-8. Any other is in the charset of the system where the file was made,
     * which is not recorded: it is detected from the names, and only replaces the
     * default one when the names it gives are more likely.
     */
    static class EntryNames {

        private static final int MAX_SAMPLE = 1 << 14;

        private final ParseContext context;
        private final Charset fallback;
        /** names that are not UTF-8, one per line */
        private final ByteArrayOutputStream sample = new ByteArrayOutputStream();
        /** the sample has the names of the whole archive, from its central directory */
        private boolean sampleComplete;
        /** size of the sample that asks for a new detection, while the default charset is in use */
        private int nextDetection;
        private Charset charset;

        EntryNames(ParseContext context, String encoding) {
            this.context = context;
            Charset charset = FALLBACK_CHARSET;
            try {
                if (encoding != null) {
                    charset = Charset.forName(encoding);
                }
            } catch (IllegalArgumentException e) {
                // keep the default
            }
            this.fallback = charset;
            this.charset = charset;
        }

        /** With the central directory, the charset is detected once, from all the names. */
        void setSample(CentralDirectory directory) {
            for (ZipArchiveEntry entry : directory.entries) {
                if (sample.size() >= MAX_SAMPLE) {
                    break;
                }
                if (needsDetection(entry)) {
                    addToSample(entry.getRawName());
                }
            }
            sampleComplete = true;
            if (sample.size() > 0) {
                charset = detect();
            }
        }

        private void addToSample(byte[] rawName) {
            sample.write(rawName, 0, rawName.length);
            sample.write('\n');
        }

        private static boolean needsDetection(ZipArchiveEntry entry) {
            // a Unicode path extra field is checked against the name of the header by the library
            if (entry.getNameSource() == NameSource.UNICODE_EXTRA_FIELD) {
                return false;
            }
            byte[] raw = entry.getRawName();
            return raw != null && !isValidUtf8(raw);
        }

        String decode(ZipArchiveEntry entry) {
            byte[] raw = entry.getRawName();
            if (!needsDetection(entry)) {
                // UTF-8 written without its flag, as several tools do
                if (raw != null && entry.getNameSource() == NameSource.NAME) {
                    return new String(raw, StandardCharsets.UTF_8);
                }
                return entry.getName();
            }
            // Without the central directory, the names are known as the entries are read. A charset
            // other than the default is kept, so that the next entries of a folder find it.
            if (!sampleComplete && charset.equals(fallback) && sample.size() < MAX_SAMPLE) {
                addToSample(raw);
                if (sample.size() >= nextDetection) {
                    charset = detect();
                    nextDetection = 2 * sample.size();
                }
            }
            return new String(raw, charset);
        }

        private Charset detect() {
            EncodingDetector detector = context.get(EncodingDetector.class);
            if (detector != null) {
                byte[] names = sample.toByteArray();
                try (TikaInputStream in = TikaInputStream.get(names)) {
                    List<EncodingResult> results = detector.detect(in, new Metadata(), context);
                    Charset detected = results.isEmpty() ? null : results.get(0).getDecodeAs();
                    return choose(names, detected, fallback);

                } catch (IOException | RuntimeException e) {
                    // use the default
                }
            }
            return fallback;
        }

        /**
         * A few short names are little for a detector, and most of the zips whose
         * names are not UTF-8 have them in the default charset. The detected one is
         * only used if the names it gives have fewer unlikely characters.
         */
        static Charset choose(byte[] names, Charset detected, Charset fallback) {
            // these names are known not to be UTF-8
            if (detected == null || detected.equals(fallback) || detected.equals(StandardCharsets.UTF_8) || detected.equals(StandardCharsets.US_ASCII)) {
                return fallback;
            }
            return countUnlikely(new String(names, detected)) < countUnlikely(new String(names, fallback)) ? detected : fallback;
        }

        /**
         * @return how many characters are not expected in a name, and are what the
         *         accented letters become in a wrong charset: line drawing and control
         *         characters, a symbol between two letters, and a letter whose case is
         *         not the one of the letters around it. Other symbols are not counted:
         *         names do have them, and another charset may turn them into letters.
         */
        private static int countUnlikely(String names) {
            int count = 0;
            for (int i = 0; i < names.length(); i++) {
                char c = names.charAt(i);
                if (c < 0x80 || Character.isSurrogate(c)) {
                    continue;
                }
                char previous = i > 0 ? names.charAt(i - 1) : 0;
                char next = i + 1 < names.length() ? names.charAt(i + 1) : 0;
                int type = Character.getType(c);
                if (c < 0xA0 || c >= 0x2500 && c < 0x25A0 || c == 0xFFFD || type == Character.MODIFIER_LETTER || type == Character.PRIVATE_USE) {
                    count++;
                } else if (!Character.isLetterOrDigit(c)) {
                    // an accent alone is used as an apostrophe
                    if (type != Character.MODIFIER_SYMBOL && Character.isLetter(previous) && Character.isLetter(next)) {
                        count++;
                    }
                } else if (Character.isUpperCase(c) && Character.isLowerCase(previous)) {
                    count++;
                } else if (Character.isLowerCase(c) && Character.isUpperCase(previous) && Character.isUpperCase(next)) {
                    count++;
                }
            }
            return count;
        }

        private static boolean isValidUtf8(byte[] bytes) {
            try {
                StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(bytes));
                return true;
            } catch (CharacterCodingException e) {
                return false;
            }
        }
    }

    private void handleEntry(EntryInputStreamFactory factory, ArchiveEntry entry, Archive archive) throws TikaException, SAXException, IOException {

        String name = getEntryName(entry, archive);
        String parent = getParent(name, archive);
        if (!entry.isDirectory()) {
            parseEntry(parent, name, factory, entry, archive);
        } else {
            if (!archive.folders.contains(name)) {
                parseEntry(parent, name, factory, entry, archive);
                archive.folders.add(name);
            } else {
                // already created as the folder of an entry
                matchCentralEntry(factory, entry, archive);
            }
        }
        if (entry instanceof ZipArchiveEntry) {
            archive.addEntry((ZipArchiveEntry) entry, factory.getSource() instanceof ZipArchiveInputStream);
        }
        if (Thread.currentThread().isInterrupted())
            throw new TikaException("Parsing Interrupted");
    }

    /**
     * Reads the entries that the sequential reading did not reach.
     *
     * @param storedWithDescriptor
     *            it stopped at an entry that is not compressed and has its size
     *            after its data
     */
    private void parseRemainingEntries(TikaInputStream stream, Archive archive, TemporaryResources tmp, boolean storedWithDescriptor)
            throws IOException, SAXException, TikaException {

        archive.secondReading = true;
        if (archive.directory == null && !archive.noDirectory) {
            // the content is only available as a stream: a copy of it is needed to read the central directory
            try (InputStream is = getNewInputStream(new CloseShieldInputStream(stream), archive.context)) {
                ZipFile.Builder builder = ZipFile.builder().setFile(TikaInputStream.get(is, tmp, null).getFile());
                archive.setDirectory(CentralDirectory.open(builder, archive.encoding));
                // the entries already read
                for (ZipArchiveEntry entry : archive.localEntries) {
                    if (archive.directory.match(entry) == null) {
                        archive.localOnly.add(entry.getName());
                    }
                }
            } catch (IOException e) {
                if (!storedWithDescriptor) {
                    throw e;
                }
                archive.noDirectory = true;
            }
        }
        if (archive.directory != null) {
            parseEntriesNotRead(archive);

        } else if (storedWithDescriptor) {
            // No central directory, as in most of the carved zips: the end of the entry is searched for
            // in its data. It is not the first choice because the data may have the same signature.
            try (InputStream is = getNewInputStream(new CloseShieldInputStream(stream), archive.context);
                    ZipArchiveInputStream zis = new ZipArchiveInputStream(is, archive.encoding, true, true)) {
                int alreadyRead = archive.localEntriesRead;
                int index = 0;
                ZipArchiveEntry entry;
                while ((entry = zis.getNextEntry()) != null) {
                    if (index++ >= alreadyRead) {
                        handleEntry(getEISFactory(zis, entry), entry, archive);
                    }
                }
                archive.allLocalEntriesRead = true;
            }
        }
    }

    private void parseEntriesNotRead(Archive archive) throws IOException, SAXException, TikaException {
        CentralDirectory directory = archive.directory;
        if (directory == null) {
            return;
        }
        for (ZipArchiveEntry entry : directory.entries) {
            if (directory.read.add(entry)) {
                if (archive.allLocalEntriesRead) {
                    archive.centralOnly.add(entry.getName());
                }
                handleEntry(getEISFactory(directory.zipFile, entry), entry, archive);
            }
        }
    }

    private InputStream getNewInputStream(InputStream stream, ParseContext context) throws IOException {
        try {
            stream.reset();
            return stream;

        } catch (IOException e) {
            IStreamSource streamFactory = context.get(IStreamSource.class);
            if (streamFactory != null) {
                return streamFactory.getSeekableInputStream();
            }
            throw new IOException("Fail to create a new InputStream: no IStreamSource in context");
        }
    }

    private interface EntryInputStreamFactory {

        boolean canReadEntryData();

        InputStream getInputStream() throws IOException;

        Object getSource();

    }

    private EntryInputStreamFactory getEISFactory(ArchiveInputStream ais, ArchiveEntry entry) {
        return new EntryInputStreamFactory() {
            @Override
            public boolean canReadEntryData() {
                return ais.canReadEntryData(entry);
            }

            @Override
            public InputStream getInputStream() throws IOException {
                return new CloseShieldInputStream(ais);
            }

            @Override
            public Object getSource() {
                return ais;
            }
        };
    }

    private EntryInputStreamFactory getEISFactory(ZipFile zipFile, ZipArchiveEntry zipEntry) {
        return new EntryInputStreamFactory() {
            @Override
            public boolean canReadEntryData() {
                return zipFile.canReadEntryData(zipEntry);
            }

            @Override
            public InputStream getInputStream() throws IOException {
                return zipFile.getInputStream(zipEntry);
            }

            @Override
            public Object getSource() {
                return zipFile;
            }
        };
    }

    private String getEntryName(ArchiveEntry entry, Archive archive) throws TikaException, UnsupportedEncodingException {
        String name = entry instanceof ZipArchiveEntry ? archive.names.decode((ZipArchiveEntry) entry) : entry.getName();
        if (name != null) {
            if (name.endsWith("/"))
                name = name.substring(0, name.length() - 1);
            if (archive.isCarved) {
                int MAX_LEN = 1024;
                if (name.length() > MAX_LEN)
                    throw new TikaException("Zip entry name too long");

                byte[] bytes = name.getBytes("windows-1252");
                for (byte b : bytes)
                    if (b >= 0 && b < 0x20 && b != 0x09)
                        throw new TikaException("Invalid char in zip entry");

            }
        }
        return name;
    }

    private String getParent(String path, Archive archive) throws SAXException, IOException, TikaException {
        String parentPath = Util.getParentPath(path);
        if (parentPath == null)
            return null;
        if (!archive.folders.contains(parentPath)) {
            String grandParent = getParent(parentPath, archive);
            createParent(parentPath, grandParent, archive);
            archive.folders.add(parentPath);
        }
        return parentPath;
    }

    private void createParent(String name, String parent, Archive archive) throws SAXException, IOException, TikaException {
        // a file may come before the entry of its folder, which has the dates of the folder
        ZipArchiveEntry folder = archive.directory != null ? archive.directory.peekFolder(name) : null;
        if (folder != null) {
            parseEntry(parent, name, getEISFactory(archive.directory.zipFile, folder), folder, archive);
            return;
        }
        Metadata entrydata = new Metadata();
        entrydata.set(TikaCoreProperties.RESOURCE_NAME_KEY, name);
        entrydata.set(ExtraProperties.EMBEDDED_FOLDER, "true");
        entrydata.set(ExtraProperties.ITEM_VIRTUAL_ID, name);
        entrydata.set(ExtraProperties.PARENT_VIRTUAL_ID, parent);
        EmbeddedDocuments.parseEmbedded(archive.extractor, new ByteArrayInputStream(new byte[0]), archive.xhtml, entrydata, archive.context, true);
    }

    /**
     * @return the entry of the central directory for an entry read in sequence, or
     *         the entry itself if it comes from the central directory
     */
    private ZipArchiveEntry matchCentralEntry(EntryInputStreamFactory factory, ArchiveEntry entry, Archive archive) {
        if (!(entry instanceof ZipArchiveEntry)) {
            return null;
        }
        if (factory.getSource() instanceof ZipFile) {
            return (ZipArchiveEntry) entry;
        }
        if (archive.directory == null) {
            return null;
        }
        ZipArchiveEntry central = archive.directory.match((ZipArchiveEntry) entry);
        if (central == null) {
            archive.localOnly.add(entry.getName());

        } else if (!central.getName().equals(entry.getName())) {
            // the same entry with two names: the tools that follow the central directory show the other one
            archive.localOnly.add(entry.getName());
            archive.centralOnly.add(central.getName());
        }
        return central;
    }

    private static void setDate(Metadata metadata, Property property, Date date) {
        if (date != null) {
            metadata.set(property, date);
        }
    }

    private static void setDates(ArchiveEntry entry, ZipArchiveEntry central, Metadata metadata) {
        if (entry instanceof ZipArchiveEntry) {
            setZipDates((ZipArchiveEntry) entry, central, metadata);

        } else if (entry instanceof SevenZArchiveEntry) {
            // the dates of a 7z entry are optional, and asking for one it does not have is an error
            SevenZArchiveEntry sevenZ = (SevenZArchiveEntry) entry;
            setDate(metadata, TikaCoreProperties.MODIFIED, sevenZ.getHasLastModifiedDate() ? sevenZ.getLastModifiedDate() : null);
            setDate(metadata, TikaCoreProperties.CREATED, sevenZ.getHasCreationDate() ? sevenZ.getCreationDate() : null);
            setDate(metadata, ExtraProperties.ACCESSED, sevenZ.getHasAccessDate() ? sevenZ.getAccessDate() : null);

        } else {
            setDate(metadata, TikaCoreProperties.MODIFIED, entry.getLastModifiedDate());
        }
    }

    /**
     * A zip may have the dates of an entry in three places. The extended timestamp
     * (Unix) and the NTFS extra fields are in UTC, and each tool writes them in the
     * local header, in the central directory or in both. The field of the header is
     * the local time of the system that made the file, with a resolution of 2
     * seconds: it only has the modification date and is the last choice.
     */
    private static void setZipDates(ZipArchiveEntry entry, ZipArchiveEntry central, Metadata metadata) {
        ZipArchiveEntry[] sources = central != null && central != entry ? new ZipArchiveEntry[] { entry, central } : new ZipArchiveEntry[] { entry };
        Date modified = null, created = null, accessed = null;
        for (ZipArchiveEntry source : sources) {
            ZipExtraField field = source.getExtraField(X5455_ExtendedTimestamp.HEADER_ID);
            if (field instanceof X5455_ExtendedTimestamp) {
                X5455_ExtendedTimestamp unix = (X5455_ExtendedTimestamp) field;
                if (modified == null && unix.isBit0_modifyTimePresent()) {
                    modified = unix.getModifyJavaTime();
                }
                if (accessed == null && unix.isBit1_accessTimePresent()) {
                    accessed = unix.getAccessJavaTime();
                }
                if (created == null && unix.isBit2_createTimePresent()) {
                    created = unix.getCreateJavaTime();
                }
            }
        }
        for (ZipArchiveEntry source : sources) {
            ZipExtraField field = source.getExtraField(X000A_NTFS.HEADER_ID);
            if (field instanceof X000A_NTFS) {
                X000A_NTFS ntfs = (X000A_NTFS) field;
                if (modified == null) {
                    modified = ntfs.getModifyJavaTime();
                }
                if (accessed == null) {
                    accessed = ntfs.getAccessJavaTime();
                }
                if (created == null) {
                    created = ntfs.getCreateJavaTime();
                }
            }
        }
        if (modified == null) {
            modified = entry.getLastModifiedDate();
        }
        setDate(metadata, TikaCoreProperties.MODIFIED, modified);
        setDate(metadata, TikaCoreProperties.CREATED, created);
        setDate(metadata, ExtraProperties.ACCESSED, accessed);
    }

    private void parseEntry(String parent, String name, EntryInputStreamFactory factory, ArchiveEntry entry, Archive archive)
            throws SAXException, IOException, TikaException {
        Metadata entrydata = new Metadata();
        if (entry.getSize() != -1) {
            entrydata.set(HttpHeaders.CONTENT_LENGTH, Long.toString(entry.getSize()));
        }
        if (name != null && name.length() > 0) {
            entrydata.set(TikaCoreProperties.RESOURCE_NAME_KEY, name);
            entrydata.set(TikaCoreProperties.EMBEDDED_RELATIONSHIP_ID, name);
            entrydata.set(ExtraProperties.ITEM_VIRTUAL_ID, name);
        }
        boolean encryptedEntry = false;
        ZipArchiveEntry central = null;
        if (entry instanceof ZipArchiveEntry) {
            ZipArchiveEntry zae = (ZipArchiveEntry) entry;
            if (!factory.canReadEntryData()) {
                if (zae.getGeneralPurposeBit().usesEncryption()) {
                    archive.encrypted = true;
                    encryptedEntry = true;
                }

                // The end of an entry that is not compressed and has its size after its data can not be
                // found in sequence: nothing is sent to the extractor and the archive is read in another way
                boolean usesDataDescriptor = zae.getGeneralPurposeBit().usesDataDescriptor();
                if (usesDataDescriptor && zae.getMethod() == ZipEntry.STORED && !archive.secondReading) {
                    throw new UnsupportedZipFeatureException(UnsupportedZipFeatureException.Feature.DATA_DESCRIPTOR, zae);
                }
            }
            central = matchCentralEntry(factory, entry, archive);
            if (central != null) {
                // only the central directory has these
                String comment = central.getComment();
                if (comment != null && !comment.isEmpty()) {
                    entrydata.set(Zip.COMMENT, comment);
                }
                if (central.getUnixMode() != 0) {
                    entrydata.set(Zip.UNIX_MODE, central.getUnixMode());
                }
            }
            if (encryptedEntry) {
                entrydata.set(Zip.ENCRYPTED, true);
            }
        }
        setDates(entry, central, entrydata);
        entrydata.set(ExtraProperties.PARENT_VIRTUAL_ID, parent);
        if (entry.isDirectory())
            entrydata.set(ExtraProperties.EMBEDDED_FOLDER, "true");
        if (archive.extractor.shouldParseEmbedded(entrydata, archive.context)) {
            // the stream is wrapped with a TikaInputStream, which supports the mark/reset
            // needed by detectors, and its temporary files are deleted at the end
            try (InputStream is = encryptedEntry ? new EncryptedEntryStream((ZipArchiveEntry) entry) : factory.getInputStream()) {
                EmbeddedDocuments.parseEmbedded(archive.extractor, is, archive.xhtml, entrydata, archive.context, true);
            }
        }
    }

    /**
     * The content of an encrypted entry: it can not be read, but the entry is sent
     * to the extractor so that its name, size and dates are known.
     */
    private static class EncryptedEntryStream extends InputStream {

        private final ZipArchiveEntry entry;

        private EncryptedEntryStream(ZipArchiveEntry entry) {
            this.entry = entry;
        }

        @Override
        public int read() throws IOException {
            throw new UnsupportedZipFeatureException(Feature.ENCRYPTION, entry);
        }
    }

    // Pending a fix for COMPRESS-269, we have to wrap ourselves
    private static class SevenZWrapper extends ArchiveInputStream {
        private SevenZFile file;

        private SevenZWrapper(SevenZFile file) {
            this.file = file;
        }

        @Override
        public int read() throws IOException {
            return file.read();
        }

        @Override
        public int read(byte[] b) throws IOException {
            return file.read(b);
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            return file.read(b, off, len);
        }

        @Override
        public ArchiveEntry getNextEntry() throws IOException {
            return file.getNextEntry();
        }

        @Override
        public void close() throws IOException {
            file.close();
        }
    }

}
