package iped.parsers.signal;

import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Contact cards sent in a message: the shared_contacts column holds them as a JSON list,
 * serialized from Signal's Contact class (contactshare/Contact.kt).
 */
final class SignalSharedContacts {

    private static final Logger LOGGER = LoggerFactory.getLogger(SignalSharedContacts.class);

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private SignalSharedContacts() {
    }

    /** One line per contact: its name, organization, phone numbers, emails and addresses. */
    static List<String> describe(String json) {
        List<String> contacts = new ArrayList<>();
        if (json == null || json.isBlank())
            return contacts;
        try {
            JsonNode root = MAPPER.readTree(json);
            if (root == null || !root.isArray())
                return contacts;
            for (JsonNode contact : root) {
                List<String> parts = new ArrayList<>();
                add(parts, name(contact.path("name")));
                add(parts, text(contact.path("organization")));
                for (JsonNode phone : contact.path("phoneNumbers"))
                    add(parts, text(phone.path("number")));
                for (JsonNode email : contact.path("emails"))
                    add(parts, text(email.path("email")));
                for (JsonNode address : contact.path("postalAddresses"))
                    add(parts, address(address));
                if (!parts.isEmpty())
                    contacts.add(String.join(", ", parts));
            }
        } catch (Exception e) {
            LOGGER.warn("Could not read Signal shared contacts: {}", e.getMessage());
        }
        return contacts;
    }

    private static String name(JsonNode name) {
        List<String> parts = new ArrayList<>();
        for (String field : new String[] { "prefix", "givenName", "middleName", "familyName", "suffix" })
            add(parts, text(name.path(field)));
        if (parts.isEmpty())
            add(parts, text(name.path("nickname")));
        return parts.isEmpty() ? null : String.join(" ", parts);
    }

    private static String address(JsonNode address) {
        List<String> parts = new ArrayList<>();
        for (String field : new String[] { "street", "poBox", "neighborhood", "city", "region", "postalCode",
                "country" })
            add(parts, text(address.path(field)));
        return parts.isEmpty() ? null : String.join(" ", parts);
    }

    private static String text(JsonNode node) {
        return node.isTextual() && !node.asText().isBlank() ? node.asText().strip() : null;
    }

    private static void add(List<String> parts, String value) {
        if (value != null)
            parts.add(value);
    }
}
