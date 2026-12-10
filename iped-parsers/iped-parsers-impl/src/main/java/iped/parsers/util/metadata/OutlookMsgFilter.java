package iped.parsers.util.metadata;

import java.util.Set;

import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Message;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.Property;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.metadata.filter.MetadataFilterBase;

import iped.parsers.util.Messages;
import iped.properties.ExtraProperties;
import iped.properties.LegacyTikaKeys;
import iped.properties.MediaTypes;

/**
 * Sets the subject, date, sender and recipients of the Outlook messages (msg)
 * as the email parsers do.
 */
public class OutlookMsgFilter extends MetadataFilterBase {

    private final Set<String> basicMailHeaders;

    /**
     * @param basicMailHeaders
     *            headers already stored in other keys, their raw headers are
     *            removed
     */
    public OutlookMsgFilter(Set<String> basicMailHeaders) {
        this.basicMailHeaders = basicMailHeaders;
    }

    @Override
    protected void filter(Metadata metadata) {
        if (!metadata.get(HttpHeaders.CONTENT_TYPE).equals(MediaTypes.OUTLOOK_MSG.toString()))
            return;

        String subject = metadata.get(TikaCoreProperties.TITLE);
        if (subject == null || subject.isEmpty())
            subject = Messages.getString("MetadataUtil.NoSubject");
        metadata.set(ExtraProperties.MESSAGE_SUBJECT, subject);

        if (metadata.get(TikaCoreProperties.CREATED) != null)
            metadata.set(ExtraProperties.COMMUNICATION_DATE, metadata.get(TikaCoreProperties.CREATED));

        String value = metadata.get(LegacyTikaKeys.of(Message.MESSAGE_FROM));
        if (value == null)
            value = "";
        if (metadata.get(LegacyTikaKeys.of(Message.MESSAGE_FROM_NAME)) != null
                && !value.toLowerCase().contains(metadata.get(LegacyTikaKeys.of(Message.MESSAGE_FROM_NAME)).toLowerCase()))
            value += " " + metadata.get(LegacyTikaKeys.of(Message.MESSAGE_FROM_NAME));
        if (metadata.get(LegacyTikaKeys.of(Message.MESSAGE_FROM_EMAIL)) != null
                && !value.toLowerCase().contains(metadata.get(LegacyTikaKeys.of(Message.MESSAGE_FROM_EMAIL)).toLowerCase()))
            value += " \"" + metadata.get(LegacyTikaKeys.of(Message.MESSAGE_FROM_EMAIL)) + "\"";
        metadata.set(LegacyTikaKeys.of(Message.MESSAGE_FROM), value);

        // deduplicate basic headers
        metadata.remove("subject");
        for (String meta : basicMailHeaders) {
            metadata.remove(LegacyTikaKeys.of(Message.MESSAGE_RAW_HEADER_PREFIX + meta));
        }

        // TODO remove metadata until that is consistent across email parsers
        metadata.remove(LegacyTikaKeys.of(Message.MESSAGE_FROM_NAME));
        metadata.remove(LegacyTikaKeys.of(Message.MESSAGE_FROM_EMAIL));

        normalizeRecipients(metadata, LegacyTikaKeys.of(Message.MESSAGE_TO), Message.MESSAGE_TO_NAME, Message.MESSAGE_TO_DISPLAY_NAME,
                Message.MESSAGE_TO_EMAIL);
        normalizeRecipients(metadata, LegacyTikaKeys.of(Message.MESSAGE_CC), Message.MESSAGE_CC_NAME, Message.MESSAGE_CC_DISPLAY_NAME,
                Message.MESSAGE_CC_EMAIL);
        normalizeRecipients(metadata, LegacyTikaKeys.of(Message.MESSAGE_BCC), Message.MESSAGE_BCC_NAME, Message.MESSAGE_BCC_DISPLAY_NAME,
                Message.MESSAGE_BCC_EMAIL);

    }

    private static void normalizeRecipients(Metadata metadata, String destMeta, Property recipMetaName,
            Property recipMetaDisplayName, Property recipMetaEmail) {
        String[] recipientNames = metadata.getValues(LegacyTikaKeys.of(recipMetaName));
        String[] recipientsDisplay = metadata.getValues(LegacyTikaKeys.of(recipMetaDisplayName));
        String[] recipientsEmails = metadata.getValues(LegacyTikaKeys.of(recipMetaEmail));
        metadata.remove(destMeta);
        // TODO remove metadata until that is consistent across email parsers
        metadata.remove(LegacyTikaKeys.of(recipMetaName));
        metadata.remove(LegacyTikaKeys.of(recipMetaDisplayName));
        metadata.remove(LegacyTikaKeys.of(recipMetaEmail));
        int length = Math.max(Math.max(recipientNames.length, recipientsDisplay.length), recipientsEmails.length);
        for (int i = 0; i < length; i++) {
            String value = "";
            if (i < recipientNames.length && recipientNames[i] != null)
                value = recipientNames[i].trim();
            if (i < recipientsDisplay.length && recipientsDisplay[i] != null
                    && !value.toLowerCase().contains(recipientsDisplay[i].toLowerCase().trim()))
                value += " " + recipientsDisplay[i].trim();
            if (i < recipientsEmails.length && recipientsEmails[i] != null
                    && !value.toLowerCase().contains(recipientsEmails[i].toLowerCase().trim()))
                value += " \"" + recipientsEmails[i].trim() + "\"";
            metadata.addTrusted(destMeta, value);
        }
    }

}
