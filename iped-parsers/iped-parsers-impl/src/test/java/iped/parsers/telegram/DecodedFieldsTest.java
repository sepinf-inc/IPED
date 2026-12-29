package iped.parsers.telegram;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;

import org.apache.tika.metadata.Metadata;
import org.junit.Test;

import iped.utils.DateUtil;

public class DecodedFieldsTest {

    @Test
    public void testSelectMessageFields() {
        Map<String, Object> decoded = new HashMap<>();
        // already mapped to standard properties
        decoded.put("id", "10");
        decoded.put("message", "text");
        decoded.put("date", "1700000000");
        decoded.put("out", "true");
        decoded.put("from_id", "TL_peerUser{user_id=1}");
        // raw bit mask and client side field
        decoded.put("flags", "1024");
        decoded.put("stickerVerified", "1");
        // default values of absent fields
        decoded.put("silent", "false");
        decoded.put("views", "0");
        decoded.put("entities", "[]");
        decoded.put("post_author", "");
        decoded.put("ttl", null);
        // fields to keep
        decoded.put("pinned", "true");
        decoded.put("grouped_id", "13579");
        decoded.put("reply_to", "TL_messageReplyHeader{reply_to_msg_id=5}");

        Map<String, String> fields = DecodedFields.select(decoded, DecodedFields.MESSAGE_MAPPED);

        assertEquals(Arrays.asList("grouped_id", "pinned", "reply_to"), Arrays.asList(fields.keySet().toArray()));
        assertEquals("true", fields.get("pinned"));
        assertEquals("13579", fields.get("grouped_id"));
        assertEquals("TL_messageReplyHeader{reply_to_msg_id=5}", fields.get("reply_to"));
    }

    @Test
    public void testSelectChatAndUserFields() {
        Map<String, Object> decoded = new HashMap<>();
        decoded.put("id", "20");
        decoded.put("title", "Group");
        decoded.put("username", "name");
        decoded.put("participants_count", "3");
        decoded.put("megagroup", "true");
        decoded.put("date", "1700000000");

        Map<String, String> chat = DecodedFields.select(decoded, DecodedFields.CHAT_MAPPED);
        assertEquals(2, chat.size());
        assertEquals("true", chat.get("megagroup"));
        // Unix time converted to a date
        assertEquals(DateUtil.dateToString(new Date(1700000000000L)), chat.get("date"));

        decoded.clear();
        decoded.put("id", "30");
        decoded.put("first_name", "First");
        decoded.put("phone", "000");
        decoded.put("bot", "true");
        decoded.put("status", "TL_userStatusOffline{expires=1700000000}");

        Map<String, String> user = DecodedFields.select(decoded, DecodedFields.USER_MAPPED);
        assertEquals(2, user.size());
        assertEquals("true", user.get("bot"));
        assertEquals("TL_userStatusOffline{expires=1700000000}", user.get("status"));

        assertTrue(DecodedFields.select(null, DecodedFields.USER_MAPPED).isEmpty());
    }

    @Test
    public void testAddToMetadata() {
        Map<String, String> fields = new HashMap<>();
        fields.put("bot", "true");
        Metadata metadata = new Metadata();
        DecodedFields.addTo(metadata, fields);
        DecodedFields.addTo(metadata, null);

        assertEquals(1, metadata.size());
        assertEquals("true", metadata.get(DecodedFields.PREFIX + "bot"));
        assertNull(metadata.get("bot"));
    }
}
