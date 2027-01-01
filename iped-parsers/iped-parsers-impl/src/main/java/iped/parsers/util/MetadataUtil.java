package iped.parsers.util;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.apache.tika.exception.TikaException;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.IPTC;
import org.apache.tika.metadata.Message;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.Office;
import org.apache.tika.metadata.Property;
import org.apache.tika.metadata.TIFF;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.metadata.filter.CompositeMetadataFilter;
import org.apache.tika.metadata.filter.ExcludeFieldMetadataFilter;
import org.apache.tika.metadata.filter.MetadataFilter;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.image.ImageMetadataExtractor;
import org.apache.tika.parser.ParseContext;

import iped.data.IItem;
import iped.parsers.ocr.OCRParser;
import iped.parsers.standard.RawStringParser;
import iped.parsers.standard.StandardParser;
import iped.parsers.util.metadata.BasicPropsPrefixFilter;
import iped.parsers.util.metadata.CommonPrefixFilter;
import iped.parsers.util.metadata.ContentTypePrefixFilter;
import iped.parsers.util.metadata.DuplicateKeysFilter;
import iped.parsers.util.metadata.DuplicateValuesFilter;
import iped.parsers.util.metadata.EmptyThumbnailKeeper;
import iped.parsers.util.metadata.EmptyValuesFilter;
import iped.parsers.util.metadata.GpsFilter;
import iped.parsers.util.metadata.HtmlMetaEchoesFilter;
import iped.parsers.util.metadata.ImageDimensionsFilter;
import iped.parsers.util.metadata.KeyCaseFilter;
import iped.parsers.util.metadata.NullKeyFilter;
import iped.parsers.util.metadata.OutlookMsgFilter;
import iped.parsers.util.metadata.RenameKeysFilter;
import iped.parsers.util.metadata.SingleValueFilter;
import iped.properties.BasicProps;
import iped.properties.ExtraProperties;
import iped.properties.MediaTypes;
import iped.utils.StringUtil;

public class MetadataUtil {

    private static Map<String, Class<?>> typesMap = Collections.synchronizedMap(new TreeMap<String, Class<?>>(StringUtil.getIgnoreCaseComparator()));

    private static Set<String> generalKeys = getGeneralKeys();

    private static Set<String> commonKeys = getCommonKeys();

    private static Map<String, Property> compositeProps = getCompositeProps();

    private static Set<String> keysToIgnore = getIgnoreKeys();

    public static Set<String> ignorePreviewMetas = getIgnorePreviewMetas();

    private static final Map<String, String> renameMap = getRenameMap();

    private static final Map<String, String> renameOrRemoveMap = getRenameOrRemoveMap();
    
    private static final Set<String> singleValueKeys = getSingleValKeys();

    private static Map<String, String> metaCaseMap = getMetaCaseMap();

    private static final Set<String> BASIC_MAIL_HEADERS = getBasicHeaders();

    private static final Set<String> RAW_MAIL_HEADERS = getRawMailHeaders();

    private static Pattern emailPattern = Pattern.compile("[0-9a-zA-Z\\+\\.\\_\\%\\-\\#\\!]+\\@[0-9a-zA-Z\\-\\.]+");

    private static final Set<String> customMetadataPrefixes = Collections.newSetFromMap(new ConcurrentHashMap<>());

    // the filters do not use the context, so the same empty one is given in all the calls
    private static final ParseContext NO_CONTEXT = new ParseContext();

    /**
     * The steps of {@link #normalizeMetadata(Metadata)}. Their order matters: most
     * of them depend on the keys renamed or removed by the previous ones. It is
     * created once, after the tables above, and it is used by all the threads.
     */
    private static final MetadataFilter NORMALIZER = new CompositeMetadataFilter(List.of(
            new NullKeyFilter(),
            new EmptyThumbnailKeeper(new CompositeMetadataFilter(List.of(
                    new ExcludeFieldMetadataFilter(keysToIgnore),
                    new EmptyValuesFilter(),
                    new HtmlMetaEchoesFilter(generalKeys),
                    new OutlookMsgFilter(BASIC_MAIL_HEADERS),
                    new DuplicateKeysFilter(compositeProps),
                    new GpsFilter(),
                    new KeyCaseFilter(metaCaseMap),
                    new CommonPrefixFilter(commonKeys),
                    ContentTypePrefixFilter.firstMatch(generalKeys, customMetadataPrefixes),
                    new BasicPropsPrefixFilter(),
                    new DuplicateValuesFilter(),
                    new RenameKeysFilter(renameMap, renameOrRemoveMap),
                    new SingleValueFilter(singleValueKeys),
                    new ImageDimensionsFilter())))));

    public static Map<String, Class<?>> getMetadataTypes() {
        return Collections.unmodifiableMap(typesMap);
    }

    public static boolean isBooleanField(String key) {
        Class<?> type = typesMap.get(key);
        Property property = Property.get(key);
        return type == Boolean.class || type == boolean.class
                || (property != null && property.getValueType() == Property.ValueType.BOOLEAN);
    }

    public static void setMetadataType(String metadataName, Class<?> metadataType) {
        typesMap.put(metadataName, metadataType);
    }

    /**
     * Method to add a new metadata prefix. Can be called from parsers to install a
     * new meta prefix.
     * 
     * @param metaPrefix
     */
    public static void addCustomMetadataPrefix(String metaPrefix) {
        customMetadataPrefixes.add(metaPrefix);
    }

    private static final Set<String> getBasicHeaders() {
        Collator collator = Collator.getInstance();
        collator.setStrength(Collator.PRIMARY);
        Set<String> set = new TreeSet<>(collator);
        set.addAll(Arrays.asList("From", "Subject", "To", "Bcc", "Cc", "Date"));
        return Collections.unmodifiableSet(set);
    }

    private static Set<String> getRawMailHeaders() {
        Collator collator = Collator.getInstance();
        collator.setStrength(Collator.PRIMARY);
        Set<String> headers = new TreeSet<>(collator);
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                MetadataUtil.class.getResourceAsStream("/AllowedRawMailHeaders.txt"), StandardCharsets.UTF_8))) {
            headers.addAll(reader.lines().collect(Collectors.toList()));
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        return Collections.unmodifiableSet(headers);
    }

    public static boolean isToAddRawMailHeader(String header) {
        return !BASIC_MAIL_HEADERS.contains(header) && (RAW_MAIL_HEADERS.contains(header)
                || (header.length() > 3 && header.toUpperCase().startsWith("X-")));
    }

    public static void fillRecipientAddress(Metadata metadata, String recipient) {
        if (recipient != null) {
            Matcher matcher = emailPattern.matcher(recipient);
            while (matcher.find()) {
                metadata.add(Message.MESSAGE_RECIPIENT_ADDRESS, matcher.group());
            }
        }
    }

    private static Map<String, String> getMetaCaseMap() {
        Map<String, String> metaCaseMap = new HashMap<String, String>();
        for(String key : renameOrRemoveMap.values()) {
            key = removePrefix(key);
            metaCaseMap.put(key.toLowerCase(), key);
        }
        for(String key : renameMap.values()) {
            key = removePrefix(key);
            metaCaseMap.put(key.toLowerCase(), key);
        }
        return metaCaseMap; 
    }
    
    private static String removePrefix(String key) {
        // UFED prefix doesn't need to be removed because it is not added by this class
        if (key.startsWith(ExtraProperties.IMAGE_META_PREFIX))
            return key.substring(ExtraProperties.IMAGE_META_PREFIX.length());
        if (key.startsWith(ExtraProperties.VIDEO_META_PREFIX))
            return key.substring(ExtraProperties.VIDEO_META_PREFIX.length());
        if (key.startsWith(ExtraProperties.AUDIO_META_PREFIX))
            return key.substring(ExtraProperties.AUDIO_META_PREFIX.length());
        if (key.startsWith(ExtraProperties.PDF_META_PREFIX))
            return key.substring(ExtraProperties.PDF_META_PREFIX.length());
        if (key.startsWith(ExtraProperties.HTML_META_PREFIX))
            return key.substring(ExtraProperties.HTML_META_PREFIX.length());
        if (key.startsWith(ExtraProperties.OFFICE_META_PREFIX))
            return key.substring(ExtraProperties.OFFICE_META_PREFIX.length());
        if (key.startsWith(ExtraProperties.GENERIC_META_PREFIX))
            return key.substring(ExtraProperties.GENERIC_META_PREFIX.length());
        if (key.startsWith(ExtraProperties.COMMON_META_PREFIX))
            return key.substring(ExtraProperties.COMMON_META_PREFIX.length());
        return key;
    }
    
    private static Set<String> getSingleValKeys() {
        Set<String> singleValueKeys = new HashSet<>();
        singleValueKeys.add(ExtraProperties.IMAGE_META_PREFIX + "Make");
        singleValueKeys.add(ExtraProperties.IMAGE_META_PREFIX + "Model");
        singleValueKeys.add(ExtraProperties.IMAGE_META_PREFIX + "Width");
        singleValueKeys.add(ExtraProperties.IMAGE_META_PREFIX + "Height");
        singleValueKeys.add(ExtraProperties.VIDEO_META_PREFIX + "Width");
        singleValueKeys.add(ExtraProperties.VIDEO_META_PREFIX + "Height");
        return singleValueKeys;
    }

    // if this map is updated, new prefixes should be put in removePrefix(key) see #522
    private static Map<String, String> getRenameMap() {
        Map<String, String> rename = new HashMap<String, String>();
        rename.put(ExtraProperties.IMAGE_META_PREFIX + TIFF.EQUIPMENT_MAKE.getName(), ExtraProperties.IMAGE_META_PREFIX + "Make");
        rename.put(ExtraProperties.IMAGE_META_PREFIX + TIFF.EQUIPMENT_MODEL.getName(), ExtraProperties.IMAGE_META_PREFIX + "Model");
        rename.put(ExtraProperties.IMAGE_META_PREFIX + TIFF.IMAGE_WIDTH.getName(), ExtraProperties.IMAGE_META_PREFIX + "Width");
        rename.put(ExtraProperties.IMAGE_META_PREFIX + TIFF.IMAGE_LENGTH.getName(), ExtraProperties.IMAGE_META_PREFIX + "Height");
        rename.put(ExtraProperties.VIDEO_META_PREFIX + TIFF.IMAGE_WIDTH.getName(), ExtraProperties.VIDEO_META_PREFIX + "Width");
        rename.put(ExtraProperties.VIDEO_META_PREFIX + TIFF.IMAGE_LENGTH.getName(), ExtraProperties.VIDEO_META_PREFIX + "Height");
        rename.put(ExtraProperties.UFED_META_PREFIX + "Altitude", ExtraProperties.COMMON_META_PREFIX + TikaCoreProperties.ALTITUDE.getName());
        rename.put(Message.MESSAGE_FROM.getName(), ExtraProperties.COMMUNICATION_FROM);
        rename.put(Message.MESSAGE_TO.getName(), ExtraProperties.COMMUNICATION_TO);
        return rename;
    }

    private static Map<String, String> getRenameOrRemoveMap() {
        // Properties here are renamed if is no value already associated with the new name, otherwise they are simply removed. 
        Map<String, String> renameOrRemove = new HashMap<String, String>();
        renameOrRemove.put(ExtraProperties.IMAGE_META_PREFIX + "Image Width", ExtraProperties.IMAGE_META_PREFIX + "Width");
        renameOrRemove.put(ExtraProperties.IMAGE_META_PREFIX + "Image Height", ExtraProperties.IMAGE_META_PREFIX + "Height");
        return renameOrRemove;
    }
    
    private static Set<String> getIgnorePreviewMetas() {
        ignorePreviewMetas = new HashSet<>();
        ignorePreviewMetas.add(TikaCoreProperties.RESOURCE_NAME_KEY.getName());
        ignorePreviewMetas.add(HttpHeaders.CONTENT_LENGTH.getName());
        ignorePreviewMetas.add(HttpHeaders.CONTENT_TYPE.getName());
        ignorePreviewMetas.add(StandardParser.INDEXER_CONTENT_TYPE);
        ignorePreviewMetas.add(ExtraProperties.TIKA_PARSER_USED);
        return ignorePreviewMetas;
    }

    private static Set<String> getGeneralKeys() {
        Set<String> generalKeys = new HashSet<String>();

        generalKeys.add(HttpHeaders.CONTENT_TYPE.getName());
        generalKeys.add(TikaCoreProperties.RESOURCE_NAME_KEY.getName());
        generalKeys.add(HttpHeaders.CONTENT_LENGTH.getName());
        generalKeys.add(TikaCoreProperties.EMBEDDED_RELATIONSHIP_ID.getName());
        generalKeys.add(TikaCoreProperties.ORIGINAL_RESOURCE_NAME.getName());
        generalKeys.add(TikaCoreProperties.TIKA_META_EXCEPTION_WARNING.getName());
        generalKeys.add(TikaCoreProperties.TIKA_META_EXCEPTION_EMBEDDED_STREAM.getName());
        generalKeys.add(StandardParser.INDEXER_CONTENT_TYPE);
        generalKeys.add(StandardParser.ENCRYPTED_DOCUMENT);
        generalKeys.add(StandardParser.PARSER_EXCEPTION);
        generalKeys.add(StandardParser.INDEXER_TIMEOUT);
        generalKeys.add(ExtraProperties.DELETED);
        generalKeys.add(ExtraProperties.EMBEDDED_FOLDER);
        generalKeys.add(ExtraProperties.ACCESSED.getName());
        generalKeys.add(ExtraProperties.P2P_REGISTRY_COUNT);
        generalKeys.add(ExtraProperties.SHARED_HASHES);
        generalKeys.add(ExtraProperties.SHARED_ITEMS);
        generalKeys.add(ExtraProperties.LINKED_ITEMS);
        generalKeys.add(ExtraProperties.CSAM_HASH_HITS);
        generalKeys.add(ExtraProperties.MESSAGE_SUBJECT);
        generalKeys.add(ExtraProperties.MESSAGE_IS_ATTACHMENT);
        generalKeys.add(ExtraProperties.MESSAGE_ATTACHMENT_COUNT.getName());
        generalKeys.add(ExtraProperties.ITEM_VIRTUAL_ID);
        generalKeys.add(ExtraProperties.PARENT_VIRTUAL_ID);
        generalKeys.add(ExtraProperties.LOCATIONS);
        generalKeys.add(ExtraProperties.URL);
        generalKeys.add(ExtraProperties.LOCAL_PATH);
        generalKeys.add(ExtraProperties.DOWNLOAD_DATE.getName());
        generalKeys.add(ExtraProperties.DOWNLOAD_TOTAL_BYTES);
        generalKeys.add(ExtraProperties.DOWNLOAD_RECEIVED_BYTES);
        generalKeys.add(ExtraProperties.TIKA_PARSER_USED);
        generalKeys.add(ExtraProperties.CARVEDBY_METADATA_NAME);
        generalKeys.add(ExtraProperties.CARVEDOFFSET_METADATA_NAME.getName());
        generalKeys.add(ExtraProperties.CONTACT_OF_ACCOUNT);
        generalKeys.add(ExtraProperties.USER_ACCOUNT);
        generalKeys.add(ExtraProperties.USER_ACCOUNT_TYPE);
        generalKeys.add(ExtraProperties.USER_EMAIL);
        generalKeys.add(ExtraProperties.USER_NAME);
        generalKeys.add(ExtraProperties.USER_BIRTH.getName());
        generalKeys.add(ExtraProperties.USER_PHONE);
        generalKeys.add(ExtraProperties.USER_ADDRESS);
        generalKeys.add(ExtraProperties.USER_ORGANIZATION);
        generalKeys.add(ExtraProperties.USER_URLS);
        generalKeys.add(ExtraProperties.USER_NOTES);
        generalKeys.add(ExtraProperties.THUMBNAIL_BASE64);
        generalKeys.add(ExtraProperties.DOWNLOADED_DATA);
        generalKeys.add(ExtraProperties.TRANSCRIPT_ATTR);
        generalKeys.add(ExtraProperties.CONFIDENCE_ATTR);
        generalKeys.add(OCRParser.OCR_CHAR_COUNT);
        generalKeys.add(RawStringParser.COMPRESS_RATIO);
        generalKeys.add(ExtraProperties.PARENT_VIEW_POSITION);
        generalKeys.add(ExtraProperties.MOD_TO_INTERNAL_TIME_DIFF);

        return generalKeys;
    }

    private static Map<String, Property> getCompositeProps() {
        ArrayList<Property> props = new ArrayList<Property>();

        props.add(TikaCoreProperties.CREATOR);
        props.add(TikaCoreProperties.CREATED);
        props.add(TikaCoreProperties.MODIFIED);
        props.add(TikaCoreProperties.COMMENTS);
        props.add(TikaCoreProperties.FORMAT);
        props.add(TikaCoreProperties.IDENTIFIER);
        props.add(TikaCoreProperties.CONTRIBUTOR);
        props.add(TikaCoreProperties.COVERAGE);
        props.add(TikaCoreProperties.MODIFIER);
        props.add(TikaCoreProperties.LANGUAGE);
        props.add(TikaCoreProperties.PUBLISHER);
        props.add(TikaCoreProperties.RELATION);
        props.add(TikaCoreProperties.RIGHTS);
        props.add(TikaCoreProperties.SOURCE);
        props.add(TikaCoreProperties.TYPE);
        props.add(TikaCoreProperties.TITLE);
        props.add(TikaCoreProperties.DESCRIPTION);
        props.add(TikaCoreProperties.PRINT_DATE);
        props.add(Office.KEYWORDS);
        props.add(IPTC.COPYRIGHT_OWNER_ID);
        props.add(IPTC.IMAGE_CREATOR_ID);
        props.add(IPTC.IMAGE_SUPPLIER_ID);
        props.add(IPTC.LICENSOR_ID);

        HashMap<String, Property> map = new HashMap<String, Property>();
        for (Property prop : props)
            map.put(prop.getName(), prop);
        return map;
    }

    private static Set<String> getCommonKeys() {
        Set<String> props = new HashSet<String>();
        /*
         * Commented properties below are set only by 1 parser or rarely set by other
         * parsers using Tika-1.27/iped-4.0.0, this can change in future releases.
         */
        props.add(TikaCoreProperties.CREATOR.getName());
        props.add(TikaCoreProperties.CREATED.getName());
        props.add(TikaCoreProperties.MODIFIED.getName());
        props.add(TikaCoreProperties.COMMENTS.getName());
        props.add(Office.KEYWORDS.getName());

        // set by PDF and rarely set by OpenOffice/DcXML parsers today
        // props.add(TikaCoreProperties.FORMAT.getName());

        props.add(TikaCoreProperties.MODIFIER.getName());
        props.add(TikaCoreProperties.LANGUAGE.getName());

        // set by Office and rarely set by DcXML/Iptc parsers today
        // props.add(TikaCoreProperties.PUBLISHER.getName());

        // below properties are rarely set by parsers
        // props.add(TikaCoreProperties.IDENTIFIER.getName());
        // props.add(TikaCoreProperties.CONTRIBUTOR.getName());
        // props.add(TikaCoreProperties.COVERAGE.getName());
        // props.add(TikaCoreProperties.RELATION.getName());
        // props.add(TikaCoreProperties.RIGHTS.getName());
        // props.add(TikaCoreProperties.SOURCE.getName());
        // props.add(TikaCoreProperties.TYPE.getName());

        props.add(TikaCoreProperties.TITLE.getName());
        props.add(TikaCoreProperties.DESCRIPTION.getName());

        // set only by Office parsers today
        // props.add(TikaCoreProperties.PRINT_DATE.getName());

        props.add(TikaCoreProperties.CREATOR_TOOL.getName());

        // set only by PDFParser today
        // props.add(TikaCoreProperties.METADATA_DATE.getName());

        props.add(ExtraProperties.LOCATIONS);
        props.add(TikaCoreProperties.ALTITUDE.getName());

        // set only by PDFParser today
        // props.add(TikaCoreProperties.RATING.getName());

        // set by PDFParser and rarely set by OpenOffice parser today
        // props.add(TikaCoreProperties.HAS_SIGNATURE.getName());

        return props;
    }

    private static Set<String> getIgnoreKeys() {
        Set<String> ignoredMetadata = new HashSet<String>();
        // file-system tags of metadata-extractor: they describe the temp file read by the parser, not the item.
        // Tika 4 writes them with the prefix of the unknown image tags when it reads the image from a file
        for (String key : Arrays.asList("File Name", "File Modified Date", "File Size")) {
            ignoredMetadata.add(key);
            ignoredMetadata.add(ImageMetadataExtractor.UNKNOWN_IMG_NS + key);
        }
        // candidates of each encoding detector: a diagnostic text, different in almost every item
        ignoredMetadata.add(TikaCoreProperties.ENCODING_DETECTION_TRACE.getName());
        ignoredMetadata.add(ExtraProperties.ITEM_VIRTUAL_ID);
        ignoredMetadata.add(ExtraProperties.PARENT_VIRTUAL_ID);
        ignoredMetadata.add(BasicProps.HASCHILD);
        return ignoredMetadata;
    }

    /**
     * Normalizes the metadata extracted by the parsers before it is stored in the
     * item: removes useless keys and values and gives the keys the names used in
     * the index. The steps are the filters of {@link #NORMALIZER}, in their order.
     */
    public static final void normalizeMetadata(Metadata metadata) {
        List<Metadata> list = new ArrayList<>(1);
        list.add(metadata);
        try {
            NORMALIZER.filter(list, NO_CONTEXT);
        } catch (TikaException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void normalizeKeys2(Metadata metadata) {
        HashSet<String> newkeys = new HashSet<String>();
        for (String key : metadata.names()) {
            if (generalKeys.contains(key))
                continue;
            String newKey = key;
            int i = key.lastIndexOf(':');
            if (i != -1)
                newKey = key.substring(i + 1);
            newKey = newKey.toLowerCase();
            if (!newkeys.contains(newKey)) {
                newkeys.add(newKey);
                if (!newKey.equals(key)) {
                    String[] values = metadata.getValues(key);
                    metadata.remove(key);
                    for (String val : values)
                        metadata.addTrusted(newKey, val);
                }
            } else {
                String[] values1 = metadata.getValues(newKey);
                String[] values2 = metadata.getValues(key);
                if (values1.length != values2.length)
                    continue;
                boolean equal = true;
                for (int k = 0; k < values1.length; k++)
                    if (!values1[k].equals(values2[k])) {
                        equal = false;
                        break;
                    }
                if (equal)
                    metadata.remove(key);
            }
        }
    }

    public static boolean isImageSequence(String mediaType) {
        return mediaType.equals("image/heic-sequence") || mediaType.equals("image/heif-sequence");
    }

    /**
     * Check if the item is a multiple frame image. It works only after VideoThumbTask
     * is executed.
     */
    public static boolean isAnimationImage(IItem item) {
        return MetadataUtil.isImageSequence(item.getMediaType().toString()) ||
                item.getMetadata().get(ExtraProperties.ANIMATION_FRAMES_PROP) != null;
    }


    public static boolean isImageType(MediaType mediaType) {
        return mediaType == null ? false : isImageType(mediaType.toString());
    }

    public static boolean isImageType(String mediaType) {
        return mediaType == null ? false
                : mediaType.startsWith("image/") || mediaType.equals("application/coreldraw")
                        || mediaType.equals("application/x-vnd.corel.zcf.draw.document+zip");
    }

    public static boolean isVideoType(MediaType mediaType) {
        return mediaType == null ? false : isVideoType(mediaType.toString());
    }

    public static boolean isVideoType(String mediaType) {
        return mediaType == null ? false
                : mediaType.startsWith("video/") || mediaType.startsWith("application/vnd.rn-realmedia");
    }

    public static final boolean isHtmlMediaType(MediaType mediaType) {
        return mediaType != null && (mediaType.getBaseType().equals(MediaType.TEXT_HTML)
                || mediaType.getBaseType().equals(MediaType.application("xhtml+xml")) || //$NON-NLS-1$
                mediaType.getBaseType().equals(MediaType.application("xml"))); //$NON-NLS-1$
    }

    public static final boolean isHtmlSubType(MediaType mediaType) {
        do {
            boolean hasParam = mediaType != null && mediaType.hasParameters();
            mediaType = MediaTypes.getParentType(mediaType);
            if (!hasParam && isHtmlMediaType(mediaType))
                return true;

        } while (mediaType != null);

        return false;
    }

    public static final Metadata clone(Metadata metadata) {
        Metadata clone = new Metadata();
        String[] keys = metadata.names();
        for (String key : keys) {
            String[] values = metadata.getValues(key);
            for (String val : values) {
                // the keys of Tika can only be written with the trusted API
                clone.addTrusted(key, val);
            }
        }
        return clone;
    }
    
    public static void normalizeTerms(List<String> l) {
        Set<String> set = new HashSet<>();
        for (String term : l) {
            String s = normalizeTerm(term);
            if (!s.isEmpty()) {
                set.add(s);
            }
        }
        l.clear();
        l.addAll(set);
    }

    public static String normalizeTerm(String s) {
        char[] chars = s.toCharArray();
        int pos = 0;
        boolean upper = true;
        for (int i = 0; i < chars.length; i++) {
            Character c = chars[i];
            if (Character.isLetterOrDigit(c)) {
                if (upper) {
                    c = Character.toUpperCase(c);
                    upper = false;
                }
                chars[pos++] = c;
            } else {
                upper = true;
            }
        }
        return new String(chars, 0, pos);
    }
}
