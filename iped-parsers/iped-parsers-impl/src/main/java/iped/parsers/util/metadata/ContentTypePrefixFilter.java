package iped.parsers.util.metadata;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.apache.commons.lang3.StringUtils;

import org.apache.tika.detect.apple.BPListDetector;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.metadata.filter.MetadataFilter;
import org.apache.tika.metadata.filter.MetadataFilterBase;
import org.apache.tika.mime.MediaType;

import iped.parsers.standard.StandardParser;
import iped.parsers.util.MetadataUtil;
import iped.properties.ExtraProperties;
import iped.properties.MediaTypes;

/**
 * Prefixes the keys specific of a kind of file, like the ones of videos or of
 * PDFs, with the prefix of that kind. The kind is given by the content type.
 * <p>
 * Use {@link #firstMatch(Set, Set)} to get the filter of all the kinds.
 */
public abstract class ContentTypePrefixFilter extends MetadataFilterBase {

    // keys and prefixes of keys of Tika about the content of the file
    private static final String[] TIKA_CONTENT_KEYS = { TikaCoreProperties.HAS_SIGNATURE.getName(),
            TikaCoreProperties.TIKA_META_PREFIX + "signature:", TikaCoreProperties.TIKA_META_PREFIX + "num-images",
            TikaCoreProperties.TIKA_META_PREFIX + "version-", TikaCoreProperties.TIKA_META_PREFIX + "encrypted",
            TikaCoreProperties.TIKA_META_PREFIX + "page:", TikaCoreProperties.TIKA_META_PREFIX + "xml-external-reference",
            TikaCoreProperties.TIKA_META_PREFIX + "detected-encoding", TikaCoreProperties.TIKA_META_PREFIX + "decoded-charset",
            TikaCoreProperties.TIKA_META_PREFIX + "encoding-detector" };

    // keys with uppercase letters that the HTML parser writes without its prefix,
    // by their lowercase form
    private static final Map<String, String> HTML_PARSER_KEYS = Stream
            .of(HttpHeaders.CONTENT_ENCODING.getName(), HttpHeaders.CONTENT_LANGUAGE.getName(),
                    HttpHeaders.CONTENT_LOCATION.getName(), "ICBM")
            .collect(Collectors.toMap(key -> key.toLowerCase(Locale.ROOT), key -> key));

    private final Set<String> generalKeys;

    private final Set<String> customPrefixes;

    private ContentTypePrefixFilter(Set<String> generalKeys, Set<String> customPrefixes) {
        this.generalKeys = generalKeys;
        this.customPrefixes = customPrefixes;
    }

    /**
     * Returns a filter that applies only the prefix of the first kind that the
     * content type matches: video, audio, image, PDF or, as documents, HTML and
     * office files. Other files get no prefix.
     *
     * @param generalKeys
     *            keys that never get a prefix
     * @param customPrefixes
     *            prefixes installed by parsers, keys starting with them are not
     *            prefixed again. More prefixes may be added to this set later.
     */
    public static MetadataFilter firstMatch(Set<String> generalKeys, Set<String> customPrefixes) {
        return new FirstMatch(new Video(generalKeys, customPrefixes), new Audio(generalKeys, customPrefixes),
                new Image(generalKeys, customPrefixes), new Pdf(generalKeys, customPrefixes),
                new Document(generalKeys, customPrefixes));
    }

    /**
     * Prefixes the keys if the metadata is of the kind of this filter.
     *
     * @return if the metadata is of the kind of this filter
     */
    protected abstract boolean prefix(Metadata metadata);

    @Override
    protected void filter(Metadata metadata) {
        prefix(metadata);
    }

    /**
     * Tika 4 uses its own prefix both for the keys about the parsing, which are not
     * grouped by type, and for some properties of the content of the file, which
     * are, like the other properties of the file.
     */
    private static boolean isTikaInternalKey(String key) {
        return key.startsWith(TikaCoreProperties.TIKA_META_PREFIX) && !StringUtils.startsWithAny(key, TIKA_CONTENT_KEYS);
    }

    protected void includePrefix(Metadata metadata, String prefix) {
        String[] keys = metadata.names();
        outer: for (String key : keys) {
            if (generalKeys.contains(key) || key.toLowerCase().startsWith(prefix.toLowerCase())
                    || key.startsWith(ExtraProperties.UFED_META_PREFIX)
                    || key.startsWith(ExtraProperties.COMMON_META_PREFIX)
                    || key.startsWith(ExtraProperties.CONVERSATION_PREFIX)
                    || key.startsWith(ExtraProperties.COMMUNICATION_PREFIX)
                    || isTikaInternalKey(key)) {
                continue;
            }
            for (String customPrefix : customPrefixes) {
                if (key.startsWith(customPrefix)) {
                    continue outer;
                }
            }
            String[] values = metadata.getValues(key);
            metadata.remove(key);
            for (String val : values)
                metadata.addTrusted(prefix + key, val);
        }
    }

    private static class FirstMatch extends MetadataFilterBase {

        private final ContentTypePrefixFilter[] filters;

        private FirstMatch(ContentTypePrefixFilter... filters) {
            this.filters = filters;
        }

        @Override
        protected void filter(Metadata metadata) {
            for (ContentTypePrefixFilter filter : filters) {
                if (filter.prefix(metadata)) {
                    return;
                }
            }
        }
    }

    private static class Video extends ContentTypePrefixFilter {

        private Video(Set<String> generalKeys, Set<String> customPrefixes) {
            super(generalKeys, customPrefixes);
        }

        @Override
        protected boolean prefix(Metadata metadata) {
            if (MetadataUtil.isVideoType(metadata.get(HttpHeaders.CONTENT_TYPE))
                    || MetadataUtil.isVideoType(metadata.get(StandardParser.INDEXER_CONTENT_TYPE))) {
                includePrefix(metadata, ExtraProperties.VIDEO_META_PREFIX);
                return true;
            }
            return false;
        }
    }

    private static class Audio extends ContentTypePrefixFilter {

        private Audio(Set<String> generalKeys, Set<String> customPrefixes) {
            super(generalKeys, customPrefixes);
        }

        @Override
        protected boolean prefix(Metadata metadata) {
            if (metadata.get(HttpHeaders.CONTENT_TYPE).startsWith("audio")) {
                includePrefix(metadata, ExtraProperties.AUDIO_META_PREFIX);
                return true;
            }
            return false;
        }
    }

    private static class Image extends ContentTypePrefixFilter {

        private Image(Set<String> generalKeys, Set<String> customPrefixes) {
            super(generalKeys, customPrefixes);
        }

        @Override
        protected boolean prefix(Metadata metadata) {
            if (MetadataUtil.isImageType(metadata.get(HttpHeaders.CONTENT_TYPE))) {
                includePrefix(metadata, ExtraProperties.IMAGE_META_PREFIX);
                return true;
            }
            return false;
        }
    }

    private static class Pdf extends ContentTypePrefixFilter {

        private Pdf(Set<String> generalKeys, Set<String> customPrefixes) {
            super(generalKeys, customPrefixes);
        }

        @Override
        protected boolean prefix(Metadata metadata) {
            if (metadata.get(HttpHeaders.CONTENT_TYPE).equals("application/pdf")) {
                includePrefix(metadata, ExtraProperties.PDF_META_PREFIX);
                return true;
            }
            return false;
        }
    }

    /**
     * HTML and office files. It is the last kind, used for all the content types
     * not matched by the other ones.
     */
    private static class Document extends ContentTypePrefixFilter {

        private Document(Set<String> generalKeys, Set<String> customPrefixes) {
            super(generalKeys, customPrefixes);
        }

        @Override
        protected boolean prefix(Metadata metadata) {
            String contentType = metadata.get(HttpHeaders.CONTENT_TYPE);
            MediaType mediaType = MediaType.parse(contentType);

            if (contentType.startsWith("message") ||
                    MediaTypes.OUTLOOK_MSG.toString().equals(contentType) ||
                    MediaTypes.UFED_EMAIL_MIME.toString().equals(contentType) ||
                    MediaTypes.UFED_MESSAGE_MIME.toString().equals(contentType) ||
                    BPListDetector.PLIST.toString().equals(contentType))
                return true;

            while (mediaType != null) {
                if (MetadataUtil.isHtmlMediaType(mediaType)) {
                    cleanHtmlMeta(metadata);
                    includePrefix(metadata, ExtraProperties.HTML_META_PREFIX);
                    normalizeHtmlMetaCase(metadata);
                    break;
                }
                if (mediaType.toString().equals("application/x-tika-msoffice") ||
                        mediaType.toString().equals("application/x-tika-ooxml") ||
                        mediaType.toString().equals("application/rtf")
                ) {
                    includePrefix(metadata, ExtraProperties.OFFICE_META_PREFIX);
                    break;
                }
                mediaType = MediaTypes.getParentType(mediaType);
            }
            return true;
        }

        /**
         * The names of the HTML meta tags are case-insensitive, and the HTML parser of
         * Tika 4 keeps their case in the page and gives them its prefix, so
         * normalizeCase() would keep the spelling of the first document seen. All the
         * spellings of a name are merged under its lowercase form, except for the names
         * that the parser writes without the prefix, which keep their spelling.
         */
        private static void normalizeHtmlMetaCase(Metadata metadata) {
            Map<String, List<String>> keysByCanonicalKey = new HashMap<>();
            for (String key : metadata.names()) {
                if (key.startsWith(ExtraProperties.HTML_META_PREFIX)) {
                    String name = key.substring(ExtraProperties.HTML_META_PREFIX.length()).toLowerCase(Locale.ROOT);
                    String canonicalKey = ExtraProperties.HTML_META_PREFIX + HTML_PARSER_KEYS.getOrDefault(name, name);
                    keysByCanonicalKey.computeIfAbsent(canonicalKey, k -> new ArrayList<>()).add(key);
                }
            }
            for (Entry<String, List<String>> entry : keysByCanonicalKey.entrySet()) {
                String canonicalKey = entry.getKey();
                List<String> keys = entry.getValue();
                if (keys.size() == 1 && keys.get(0).equals(canonicalKey)) {
                    continue;
                }
                List<String> values = new ArrayList<>();
                for (String key : keys) {
                    values.addAll(Arrays.asList(metadata.getValues(key)));
                    metadata.remove(key);
                }
                for (String val : values) {
                    metadata.addTrusted(canonicalKey, val);
                }
            }
        }

        private static void cleanHtmlMeta(Metadata metadata) {
            String[] keys = metadata.names();
            for (String key : keys) {
                // the HTML parser of Tika 4 already gives its prefix to the metadata of the page
                String prefix = key.startsWith(ExtraProperties.HTML_META_PREFIX) ? ExtraProperties.HTML_META_PREFIX : "";
                String name = key.substring(prefix.length());
                String newName = null;
                if (name.startsWith("3D"))
                    newName = name.substring(2);
                if (name.startsWith("\"") && name.endsWith("\"") && name.length() > 2)
                    newName = name.substring(1, name.length() - 1);
                if (newName != null && !newName.isEmpty()) {
                    String[] values = metadata.getValues(key);
                    metadata.remove(key);
                    for (String val : values)
                        metadata.addTrusted(prefix + newName, val);
                }
            }
        }
    }

}
