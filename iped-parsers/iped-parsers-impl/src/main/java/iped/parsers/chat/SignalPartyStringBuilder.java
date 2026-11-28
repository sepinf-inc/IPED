package iped.parsers.chat;

import java.util.Arrays;
import java.util.UUID;
import java.util.stream.Collectors;

import org.apache.commons.lang3.StringUtils;

/**
 * Party string of a Signal account: the name, then the phone number and the username.
 * Since phone number privacy a contact may have neither, and its account identifier (ACI)
 * is then what identifies it. With nothing else, the recipient id of the database at least
 * keeps two unidentified people apart within the case.
 */
public class SignalPartyStringBuilder extends PartyStringBuilder {

    private static final String FIELDS_SEPARATOR = " | ";
    private static final String PHONE_PREFIX = "+";

    private Long recipientId;

    /** The row of the recipient table, used only when nothing else identifies the party. */
    public SignalPartyStringBuilder withRecipientId(long recipientId) {
        this.recipientId = recipientId;
        return this;
    }

    @Override
    public String build() {
        String phone = phoneNumber;
        String id = userId;
        // Extractions may identify a party by its phone number, as WhatsApp ones do
        if (StringUtils.isBlank(phone) && isPhoneNumber(id)) {
            phone = id;
            id = null;
        }

        String usernameStr = null;
        String phoneStr = null;
        if (StringUtils.isNotBlank(username) && !StringUtils.equals(username, name)) {
            usernameStr = "@" + username;
        }
        if (StringUtils.isNotBlank(phone) && !StringUtils.equalsAny(phone, username, name)) {
            phoneStr = StringUtils.prependIfMissing(phone, PHONE_PREFIX);
        }
        String fieldsStr = Arrays.asList(phoneStr, usernameStr).stream()
                .filter(StringUtils::isNotBlank)
                .collect(Collectors.joining(FIELDS_SEPARATOR));
        if (StringUtils.isBlank(fieldsStr)) {
            if (StringUtils.isNotBlank(id)) {
                fieldsStr = "ID:" + StringUtils.removeStartIgnoreCase(id, "ACI:");
            } else if (recipientId != null) {
                fieldsStr = "rid:" + recipientId;
            }
        }

        if (StringUtils.isNoneBlank(name, fieldsStr)) {
            return name + " (" + fieldsStr + ")";
        } else if (StringUtils.isNotBlank(name)) {
            return name;
        } else if (StringUtils.isNotBlank(fieldsStr)) {
            return "[" + fieldsStr + "]";
        } else {
            return "";
        }
    }

    private static boolean isPhoneNumber(String id) {
        if (StringUtils.isBlank(id))
            return false;
        String digits = StringUtils.removeStart(id.strip(), PHONE_PREFIX);
        return digits.length() >= 6 && StringUtils.isNumeric(digits) && !isUuid(id);
    }

    private static boolean isUuid(String id) {
        try {
            UUID.fromString(id);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
