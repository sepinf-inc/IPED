package iped.properties;

import java.util.Arrays;
import java.util.List;

import org.apache.tika.metadata.Message;
import org.apache.tika.metadata.Property;
import org.apache.tika.metadata.TikaCoreProperties;

/**
 * Metadados extras produzidos pelos parsers do pacote.
 *
 * @author Nassif
 *
 */
public class ExtraProperties {

    public static final String GLOBAL_ID = "globalId"; //$NON-NLS-1$

    public static final String TIKA_PARSER_USED = TikaCoreProperties.TIKA_PARSED_BY.getName();

    public static final String DATASOURCE_READER = "X-Reader"; //$NON-NLS-1$

    public static final String EMBEDDED_FOLDER = "IpedEmbeddeFolder"; //$NON-NLS-1$

    public static final Property ACCESSED = Property.internalDate("IpedLastAccessedDate"); //$NON-NLS-1$

    public static final Property VISIT_DATE = Property.internalDate("visitDate"); //$NON-NLS-1$

    public static final Property DOWNLOAD_DATE = Property.internalDate("downloadDate"); //$NON-NLS-1$

    public static final String DOWNLOAD_TOTAL_BYTES = "totalBytes"; //$NON-NLS-1$

    public static final String DOWNLOAD_RECEIVED_BYTES = "receivedBytes"; //$NON-NLS-1$

    public static final String DELETED = "IpedDeletedEmbeddedItem"; //$NON-NLS-1$

    public static final String MESSAGE_PREFIX = "Message-"; //$NON-NLS-1$

    public static final String MESSAGE_SUBJECT = MESSAGE_PREFIX + "Subject"; //$NON-NLS-1$

    public static final String CONVERSATION_PREFIX = "Conversation:";

    public static final String CONVERSATION_ID = CONVERSATION_PREFIX + "id";

    public static final String CONVERSATION_ACCOUNT = CONVERSATION_PREFIX + "Account";

    public static final String CONVERSATION_NAME = CONVERSATION_PREFIX + "Name";

    public static final String CONVERSATION_TYPE = CONVERSATION_PREFIX + "Type";

    public static final Property CONVERSATION_IS_OWNER_ADMIN = Property.internalBoolean(CONVERSATION_PREFIX + "isOwnerAdmin");

    public static final String CONVERSATION_ADMINS = CONVERSATION_PREFIX + "Admins";

    public static final String CONVERSATION_PARTICIPANTS = CONVERSATION_PREFIX + "Participants";

    /**
     * Total number of participants as informed by the app (e.g. Telegram groups and
     * channels), which may be greater than the participants listed in the database.
     */
    public static final Property CONVERSATION_PARTICIPANTS_COUNT = Property.internalInteger(CONVERSATION_PREFIX + "participantsCount");

    public static final Property CONVERSATION_MESSAGES_COUNT = Property.internalInteger(CONVERSATION_PREFIX + "messagesCount");

    public static final Property CONVERSATION_IS_EMPTY = Property.internalBoolean(CONVERSATION_PREFIX + "isEmpty");

    public static final String CONVERSATION_SUFFIX_ID = ":id";
    public static final String CONVERSATION_SUFFIX_NAME = ":name";
    public static final String CONVERSATION_SUFFIX_PHONE = ":phoneNumber";
    public static final String CONVERSATION_SUFFIX_USERNAME = ":username";

    public static final String COMMUNICATION_PREFIX = "Communication:";

    public static final String COMMUNICATION_DIRECTION = COMMUNICATION_PREFIX + "Direction";

    public static final String COMMUNICATION_FROM = COMMUNICATION_PREFIX + "From";

    public static final String COMMUNICATION_TO = COMMUNICATION_PREFIX + "To";

    public static final Property COMMUNICATION_DATE = Property.internalDate(COMMUNICATION_PREFIX + "Date"); //$NON-NLS-1$

    public static final Property MESSAGE_DATE = COMMUNICATION_DATE;

    public static final String PARTICIPANTS = COMMUNICATION_PREFIX + "Participants";

    public static final String GROUP_ID = "GroupID";

    public static final String IS_GROUP_MESSAGE = COMMUNICATION_PREFIX + "isGroupMessage";
    public static final Property COMMUNICATION_SYSTEM_MESSAGE = Property.internalBoolean(COMMUNICATION_PREFIX + "isSystemMessage");
    public static final Property COMMUNICATION_IS_EDITED = Property.internalBoolean(COMMUNICATION_PREFIX + "isEdited");
    public static final Property COMMUNICATION_EDIT_DATE = Property.internalDate(COMMUNICATION_PREFIX + "editDate");
    // Texts of an edited message before its edits, when they can be recovered
    public static final String COMMUNICATION_PREVIOUS_VERSIONS = COMMUNICATION_PREFIX + "previousVersions";


    public static final String MESSAGE_BODY = MESSAGE_PREFIX + "Body"; //$NON-NLS-1$

    public static final String MESSAGE_IS_ATTACHMENT = Message.MESSAGE_PREFIX + "IsEmailAttachment"; //$NON-NLS-1$

    public static final Property MESSAGE_ATTACHMENT_COUNT = Property.internalInteger(Message.MESSAGE_PREFIX + "AttachmentCount"); //$NON-NLS-1$

    public static final String CSAM_HASH_HITS = "childPornHashHits"; //$NON-NLS-1$

    public static final String P2P_REGISTRY_COUNT = "p2pHistoryEntries"; //$NON-NLS-1$

    public static final String SHARED_HASHES = "sharedHashes"; //$NON-NLS-1$

    public static final String SHARED_ITEMS = "sharedItems"; //$NON-NLS-1$

    public static final String LINKED_ITEMS = "linkedItems"; //$NON-NLS-1$

    public static final String GENERIC_META_PREFIX = "meta:"; //$NON-NLS-1$

    public static final String COMMON_META_PREFIX = "common:"; //$NON-NLS-1$

    public static final String AUDIO_META_PREFIX = "audio:"; //$NON-NLS-1$

    public static final String IMAGE_META_PREFIX = "image:"; //$NON-NLS-1$

    public static final String VIDEO_META_PREFIX = "video:"; //$NON-NLS-1$

    public static final String PDF_META_PREFIX = "pdf:"; //$NON-NLS-1$

    public static final String HTML_META_PREFIX = "html:"; //$NON-NLS-1$

    public static final String OFFICE_META_PREFIX = "office:"; //$NON-NLS-1$

    public static final String UFED_META_PREFIX = "ufed:"; //$NON-NLS-1$

    public static final String UFED_ID = UFED_META_PREFIX + "id";

    public static final String UFED_FILE_ID = UFED_META_PREFIX + "file_id";

    public static final String UFED_COORDINATE_ID = UFED_META_PREFIX + "coordinate_id";

    public static final String UFED_JUMP_TARGETS = UFED_META_PREFIX + "jumpTargets";

    public static final String UFED_SOURCE_MODELS = UFED_META_PREFIX + "sourceModels";

    public static final String P2P_META_PREFIX = "p2p:"; //$NON-NLS-1$

    public static final String ITEM_VIRTUAL_ID = "itemVirtualIdentifier"; //$NON-NLS-1$

    public static final String PARENT_VIRTUAL_ID = "parentVirtualIdentifier"; //$NON-NLS-1$

    public static final String LOCATIONS = COMMON_META_PREFIX + "geo:locations"; //$NON-NLS-1$

    public static final String URL = "url"; //$NON-NLS-1$

    public static final String LOCAL_PATH = "localPath"; //$NON-NLS-1$

    public static final String USER_PHONE = "phoneNumber"; //$NON-NLS-1$

    public static final String USER_NAME = "userName"; //$NON-NLS-1$

    public static final String USER_ACCOUNT = "userAccount"; //$NON-NLS-1$

    public static final String CONTACT_OF_ACCOUNT = "contactOfAccount"; //$NON-NLS-1$

    public static final String USER_ACCOUNT_TYPE = "accountType"; //$NON-NLS-1$

    public static final String USER_EMAIL = "emailAddress"; //$NON-NLS-1$

    public static final String USER_ADDRESS = "userAddress"; //$NON-NLS-1$

    public static final String USER_ORGANIZATION = "userOrganization"; //$NON-NLS-1$

    public static final String USER_NOTES = "userNotes"; //$NON-NLS-1$

    public static final String USER_URLS = "userUrls"; //$NON-NLS-1$

    public static final Property USER_BIRTH = Property.internalDate("userBirthday"); //$NON-NLS-1$

    public static final String THUMBNAIL_BASE64 = "thumbnailBase64"; //$NON-NLS-1$

    public static final String PARENT_VIEW_POSITION = "parentViewPosition"; //$NON-NLS-1$

    public static final String CARVEDBY_METADATA_NAME = "CarvedBy"; //$NON-NLS-1$

    public static final Property CARVEDOFFSET_METADATA_NAME = Property.internalInteger("CarvedOffset"); //$NON-NLS-1$

    public static final String TRANSCRIPT_ATTR = AUDIO_META_PREFIX + "transcription";

    public static final String CONFIDENCE_ATTR = AUDIO_META_PREFIX + "transcriptConfidence";

    public static final String TIME_EVENT_ORDS = "timeEventOrds";

    public static final String TIME_EVENT_GROUPS = "timeEventGroups";

    public static final String DECODED_DATA = "isDecodedData";

    public static final String DOWNLOADED_DATA = "downloadedData";

    public static final String EXTRACTED_FILE = "extractedFile";

    public static final String MOD_TO_INTERNAL_TIME_DIFF = "modToInternalTimeDiff";

    /**
     * Set on items whose content is a single repeated byte, 0x00 or 0xFF: the
     * byte in hexadecimal, "00" or "FF". Their content is not parsed, carved or
     * indexed.
     */
    public static final String FILLED_BYTE = "filledByte";

    public static final String FACE_COUNT = "face_count";
    public static final String FACE_LOCATIONS = "face_locations";
    public static final String FACE_ENCODINGS = "face_encodings";
    public static final String FACE_AGE_LABELS = "faceAge:labels";

    public static final String SUMMARY = "ai:summary";
    public static final String CHUNK_IDS = "ai:chunkIds";
    public static final String FS_PREFIX = "fs:";
    public static final String OWNER_ID = FS_PREFIX + "ownerID";
    public static final String OWNER_LOGIN = FS_PREFIX + "ownerLogin";
    public static final String OWNER_FULL_NAME = FS_PREFIX + "ownerFullName";

    public static final String HASHDB_PREFIX = "hashDb:";
    public static final String STATUS_PROPERTY = "status";
    public static final String SET_PROPERTY = "set";
    public static final String HASHDB_STATUS = HASHDB_PREFIX + STATUS_PROPERTY;
    public static final String HASHDB_SET = HASHDB_PREFIX + SET_PROPERTY;
    
    /**
     * Property to be set if the evidence is a animated image (i.e. contain multiple
     * frames). Only set if the number of frames is greater than one.
     */
    public static final String ANIMATION_FRAMES_PROP = IMAGE_META_PREFIX + "AnimationFrames";

    public static final List<String> COMMUNICATION_BASIC_PROPS = Arrays.asList(MESSAGE_SUBJECT, MESSAGE_BODY,
            Message.MESSAGE_CC, Message.MESSAGE_BCC, Message.MESSAGE_RECIPIENT_ADDRESS, MESSAGE_IS_ATTACHMENT,
            MESSAGE_ATTACHMENT_COUNT.getName());

    /**
     * Extra attribute set to {@code "true"} on a parent evidence item when at least
     * one of its text fragments has had an embedding generated and stored in the
     * RAG vector index. Allows filtering/searching for embeddable items in the UI.
     */
    public static final String HAS_EMBEDDING = "hasEmbedding"; //$NON-NLS-1$

    /**
     * Extra attribute set to {@code "true"} when at least one text fragment with
     * useful content of an item selected for RAG could not be embedded. Those
     * fragments are not retrievable by the RAG assistant.
     */
    public static final String EMBEDDING_FAILED = "embeddingFailed"; //$NON-NLS-1$

    /**
     * Extra attribute set to {@code "true"} when the item text exceeded the RAG
     * per-item limit: text beyond it is indexed for regular search but not embedded.
     */
    public static final String EMBEDDING_TRUNCATED = "embeddingTruncated"; //$NON-NLS-1$
}
