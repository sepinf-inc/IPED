package iped.parsers.ufed;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.StringReader;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.Test;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;

import iped.parsers.ufed.model.Attachment;
import iped.parsers.ufed.model.InstantMessage;
import iped.parsers.ufed.model.Party;

/**
 * JSON of the message shown in its preview (synthetic data only).
 */
public class UfedMessageParserTest {

    private static final String BODY = "Line 1\n  \"key\": {},\nends with: {}";

    private static InstantMessage message() {
        Party from = new Party();
        from.setId("party-id");
        from.setField("Name", "Sender <b>&</b> ção 😀");

        Attachment attachment = new Attachment();
        attachment.setId("attachment-id");
        attachment.setField("Filename", "photo.jpg");

        InstantMessage message = new InstantMessage();
        message.setId("message-id");
        message.setField("Body", BODY);
        message.setFrom(from);
        message.getAttachments().add(attachment);
        return message;
    }

    /**
     * Parses with a strict reader, which rejects what a lenient one accepts, like
     * the trailing comma left when the line of an empty object was removed.
     */
    private static JsonObject parseStrict(String json) throws Exception {
        JsonReader reader = new JsonReader(new StringReader(json));
        reader.setStrictness(Strictness.STRICT);
        JsonObject object = JsonParser.parseReader(reader).getAsJsonObject();
        assertFalse(json.matches("(?s).*,\\s*[}\\]].*"));
        return object;
    }

    private static boolean hasEmptyObject(JsonElement element) {
        if (element.isJsonArray()) {
            for (JsonElement child : element.getAsJsonArray()) {
                if (hasEmptyObject(child)) {
                    return true;
                }
            }
        } else if (element.isJsonObject()) {
            if (element.getAsJsonObject().isEmpty()) {
                return true;
            }
            for (JsonElement child : element.getAsJsonObject().asMap().values()) {
                if (hasEmptyObject(child)) {
                    return true;
                }
            }
        }
        return false;
    }

    @Test
    public void testJsonIsValid() throws Exception {
        String json = new UfedMessageParser().toJson(message());
        JsonObject object = parseStrict(json);

        assertEquals("message-id", object.get("id").getAsString());
        assertEquals("InstantMessage", object.get("modelType").getAsString());
        assertEquals("photo.jpg", object.getAsJsonArray("attachments").get(0).getAsJsonObject().getAsJsonObject("fields")
                .get("Filename").getAsString());
        // pretty printed and not HTML escaped
        assertTrue(json.contains("\n  \"from\": {\n"));
        assertTrue(json.contains("Sender <b>&</b> ção 😀"));
    }

    @Test
    public void testEmptyObjectsAndArraysAreOmitted() throws Exception {
        String json = new UfedMessageParser().toJson(message());
        JsonObject object = parseStrict(json);

        // an object with only empty values, an empty map and an empty list
        assertFalse(object.has("messageExtraData"));
        assertFalse(object.has("otherModelFields"));
        assertFalse(object.has("to"));
        // the last property of a nested object
        assertFalse(object.getAsJsonObject("from").has("otherModelFields"));
        assertFalse(hasEmptyObject(object));
        // the internal attributes of the report are not shown
        assertFalse(object.has("attributes"));
    }

    @Test
    public void testTextThatLooksLikeAnEmptyObjectIsKept() throws Exception {
        String json = new UfedMessageParser().toJson(message());
        assertEquals(BODY, parseStrict(json).getAsJsonObject("fields").get("Body").getAsString());
    }

    @Test
    public void testObjectLeftEmptyIsRemovedButNotArrayElements() throws Exception {
        Map<String, Object> nested = new LinkedHashMap<>();
        nested.put("inner", new HashMap<String, Object>());

        InstantMessage message = message();
        // becomes empty after its only property is removed
        message.setField("Nested", nested);
        // the elements of an array keep their positions
        message.setField("List", Arrays.asList(new HashMap<String, Object>(), "text"));

        String json = new UfedMessageParser().toJson(message);
        JsonObject fields = parseStrict(json).getAsJsonObject("fields");

        assertFalse(fields.has("Nested"));
        assertEquals(2, fields.getAsJsonArray("List").size());
        assertTrue(fields.getAsJsonArray("List").get(0).getAsJsonObject().isEmpty());
        assertEquals("text", fields.getAsJsonArray("List").get(1).getAsString());
    }

    @Test
    public void testMessageWithoutContent() throws Exception {
        String json = new UfedMessageParser().toJson(new InstantMessage());
        JsonObject object = parseStrict(json);
        assertEquals("InstantMessage", object.get("modelType").getAsString());
        assertEquals(1, object.size());
    }

}
