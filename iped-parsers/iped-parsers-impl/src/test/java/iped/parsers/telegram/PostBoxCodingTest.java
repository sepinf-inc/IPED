package iped.parsers.telegram;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.HashMap;

import org.junit.Test;

/**
 * Edit date of iOS messages, using synthetic records in the format written by Telegram iOS (MessageHistoryTable.swift
 * and Coding.swift).
 */
public class PostBoxCodingTest {

    private static final int EDITED_HASH = -1840307943;
    private static final int SENT = 1700000000;
    private static final int EDITED = 1700000050;

    @Test
    public void testTypeHash() {
        // Values calculated with an independent implementation of the hash of Telegram iOS
        assertEquals(EDITED_HASH, PostBoxCoding.typeHash("EditedMessageAttribute"));
        assertEquals(-1951522668, PostBoxCoding.typeHash("TelegramMediaImage"));
    }

    @Test
    public void testEditedMessage() {
        Message m = read(attribute(EDITED_HASH, EDITED, 0));
        assertEquals(new Date(EDITED * 1000L), m.getEditDate());
        assertEquals(new Date(SENT * 1000L), m.getTimeStamp());
        assertEquals("text", m.getData());
    }

    @Test
    public void testEditedMessageAmongOtherAttributes() {
        Message m = read(attribute(12345, 1, 0), attribute(EDITED_HASH, EDITED, 0), new byte[] { 1, 2, 3 });
        assertEquals(new Date(EDITED * 1000L), m.getEditDate());
    }

    @Test
    public void testHiddenEdit() {
        // Changes not made by the user, like reactions
        assertNull(read(attribute(EDITED_HASH, EDITED, 1)).getEditDate());
    }

    @Test
    public void testNotEdited() {
        assertNull(read().getEditDate());
        // Another attribute with the same fields
        assertNull(read(attribute(12345, EDITED, 0)).getEditDate());
    }

    @Test
    public void testPeerIdToUserId() {
        // example from issue #3109
        assertEquals(5789427022L, PostBoxCoding.peerIdToUserId(35854198094L));
        // namespace 0, no high part: the user id is the peer id itself
        assertEquals(123456789L, PostBoxCoding.peerIdToUserId(123456789L));
        // namespace 1 (bits 32-34) must be discarded: 4418424085 = (1L << 32) + 123456789
        assertEquals(123456789L, PostBoxCoding.peerIdToUserId(4418424085L));
    }

    private static Message read(byte[]... attributes) {
        ByteBuffer key = ByteBuffer.allocate(16);
        key.putLong(20).putInt(0).putInt(SENT);

        ByteArrayOutputStream value = new ByteArrayOutputStream();
        value.write(0);
        writeInt(value, 1); // stable id
        writeInt(value, 1); // stable version
        value.write(0); // data flags
        writeInt(value, 0); // flags
        writeInt(value, 0); // tags
        value.write(0); // forward info flags
        value.write(1); // has author
        writeLong(value, 20);
        byte[] text = "text".getBytes(StandardCharsets.UTF_8);
        writeInt(value, text.length);
        value.writeBytes(text);
        writeInt(value, attributes.length);
        for (byte[] attribute : attributes) {
            writeInt(value, attribute.length);
            value.writeBytes(attribute);
        }
        writeInt(value, 0); // embedded media
        writeInt(value, 0); // referenced media

        Message m = new Message(0, null);
        new PostBoxCoding().readMessage(key.array(), value.toByteArray(), m, new HashMap<>());
        return m;
    }

    private static byte[] attribute(int typeHash, int date, int hidden) {
        ByteArrayOutputStream fields = new ByteArrayOutputStream();
        writeIntField(fields, 'd', date);
        writeIntField(fields, 'h', hidden);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(1);
        out.write('_');
        out.write(5); // object
        writeInt(out, typeHash);
        writeInt(out, fields.size());
        out.writeBytes(fields.toByteArray());
        return out.toByteArray();
    }

    private static void writeIntField(ByteArrayOutputStream out, char key, int value) {
        out.write(1);
        out.write(key);
        out.write(0); // int32
        writeInt(out, value);
    }

    private static void writeInt(ByteArrayOutputStream out, int value) {
        out.writeBytes(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array());
    }

    private static void writeLong(ByteArrayOutputStream out, long value) {
        out.writeBytes(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(value).array());
    }
}
