package iped.properties;

import org.apache.tika.mime.MediaType;
import org.apache.tika.mime.MediaTypeRegistry;

import iped.content.TikaManager;
import iped.data.IItemReader;

public class MediaTypes {

    public static final MediaType METADATA_ENTRY = MediaType.application("x-metadata-entry");
    public static final MediaType CHAT_MESSAGE_MIME = MediaType.parse("message/x-chat-message");
    public static final MediaType UFED_EMAIL_MIME = MediaType.application("x-ufed-email");
    public static final MediaType UFED_MESSAGE_MIME = MediaType.application("x-ufed-instantmessage");
    public static final MediaType UFED_ATTACHMENT_MIME = MediaType.application("x-ufed-attachment");
    public static final MediaType UFED_CALL_MIME = MediaType.application("x-ufed-call");
    public static final MediaType UFED_SMS_MIME = MediaType.application("x-ufed-sms");
    public static final MediaType UFED_MMS_MIME = MediaType.application("x-ufed-mms");
    public static final MediaType UFED_CONTACT_MIME = MediaType.application("x-ufed-contact");
    public static final MediaType UFED_USER_ACCOUNT_MIME = MediaType.application("x-ufed-useraccount");
    public static final MediaType UFED_DEVICE_INFO = MediaType.application("x-ufed-deviceinfo");
    public static final MediaType UNALLOCATED = MediaType.application("x-unallocated");
    public static final MediaType OUTLOOK_MSG = MediaType.application("vnd.ms-outlook");
    public static final MediaType DISK_IMAGE = MediaType.application("x-disk-image");
    public static final MediaType RAW_IMAGE = MediaType.application("x-raw-image");
    public static final MediaType EWF_IMAGE = MediaType.application("x-ewf-image");
    public static final MediaType EWF2_IMAGE = MediaType.application("x-ewf2-image");
    public static final MediaType E01_IMAGE = MediaType.application("x-e01-image");
    public static final MediaType EX01_IMAGE = MediaType.application("x-ex01-image");
    public static final MediaType ISO_IMAGE = MediaType.application("x-iso9660-image");
    public static final MediaType VMDK = MediaType.application("x-vmdk");
    public static final MediaType VMDK_DATA = MediaType.application("x-vmdk-data");
    public static final MediaType VMDK_DESCRIPTOR = MediaType.application("x-vmdk-descriptor");
    public static final MediaType VHD = MediaType.application("x-vhd");
    public static final MediaType VHDX = MediaType.application("x-vhdx");
    public static final MediaType VDI = MediaType.application("x-vdi");
    public static final MediaType MS_PUBLISHER = MediaType.application("x-mspublisher");

    public static final String UFED_MIME_PREFIX = "x-ufed-";

    public static MediaTypeRegistry getMediaTypeRegistry() {
        return TikaManager.getTikaConfig().getMediaTypeRegistry();
    }

    public static MediaType normalize(MediaType type) {
        return getMediaTypeRegistry().normalize(type);
    }

    public static MediaType getParentType(MediaType type) {
        MediaType parent = getMediaTypeRegistry().getSupertype(type);
        if (type != null && type.toString().contains(UFED_MIME_PREFIX) && MediaType.OCTET_STREAM.equals(parent)) {
            parent = MediaTypes.METADATA_ENTRY;
            getMediaTypeRegistry().addSuperType(type, parent);
        }
        return parent;
    }

    public static boolean isInstanceOf(MediaType instance, MediaType parent) {
        return instance != null && (instance.equals(parent) || isInstanceOf(getParentType(instance), parent));
    }

    public static boolean isMetadataEntryType(MediaType type) {
        while (type != null && !type.equals(MediaType.OCTET_STREAM)) {
            if (MediaTypes.METADATA_ENTRY.equals(type)) {
                return true;
            }
            type = getParentType(type);
        }
        return false;
    }

    public static String getMimeTypeString(IItemReader item) {
        if (item.getMediaType() != null) {
            return item.getMediaType().toString();
        }
        return null;
    }

}
