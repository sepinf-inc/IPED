package iped.parsers.signal;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A protobuf message read without its schema: each field number keeps its values in the
 * order they appear. Signal stores group changes, profile changes and other event details
 * as protobuf blobs, and only a handful of their fields are read, so generated classes
 * would add a dependency for no gain. Messages can also be built, to express a legacy
 * group change in the newer form (see {@link SignalGroupUpdates}).
 */
public class SignalProto {

    private static final int WIRE_VARINT = 0, WIRE_FIXED64 = 1, WIRE_LENGTH = 2, WIRE_FIXED32 = 5;

    private final Map<Integer, List<Object>> fields = new LinkedHashMap<>();

    public SignalProto() {
    }

    /** Parses a message, or returns null when the bytes are not a valid protobuf message. */
    public static SignalProto parse(byte[] data) {
        if (data == null)
            return null;
        try {
            SignalProto msg = new SignalProto();
            ByteBuffer in = ByteBuffer.wrap(data);
            while (in.hasRemaining()) {
                long key = readVarint(in);
                int field = (int) (key >>> 3);
                int wire = (int) (key & 7);
                if (field <= 0)
                    return null;
                switch (wire) {
                    case WIRE_VARINT:
                        msg.add(field, readVarint(in));
                        break;
                    case WIRE_FIXED64:
                        msg.add(field, in.order(java.nio.ByteOrder.LITTLE_ENDIAN).getLong());
                        break;
                    case WIRE_LENGTH:
                        long len = readVarint(in);
                        if (len < 0 || len > in.remaining())
                            return null;
                        byte[] value = new byte[(int) len];
                        in.get(value);
                        msg.add(field, value);
                        break;
                    case WIRE_FIXED32:
                        msg.add(field, (long) in.order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt());
                        break;
                    default:
                        return null;
                }
            }
            return msg;
        } catch (RuntimeException | IOException e) {
            return null;
        }
    }

    /** Parses a base64 encoded message, as Signal keeps some of them in the body column. */
    public static SignalProto parseBase64(String data) {
        if (data == null || data.isBlank())
            return null;
        try {
            return parse(Base64.getDecoder().decode(data.strip()));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static long readVarint(ByteBuffer in) throws IOException {
        long result = 0;
        for (int shift = 0; shift < 64; shift += 7) {
            byte b = in.get();
            result |= (long) (b & 0x7F) << shift;
            if ((b & 0x80) == 0)
                return result;
        }
        throw new IOException("Malformed varint");
    }

    /** Adds a value: a Long for numbers and booleans, a byte[] for strings, bytes and messages. */
    public SignalProto add(int field, Object value) {
        if (value != null) {
            if (value instanceof Boolean)
                value = ((Boolean) value) ? 1L : 0L;
            else if (value instanceof Integer)
                value = ((Integer) value).longValue();
            else if (value instanceof String)
                value = ((String) value).getBytes(StandardCharsets.UTF_8);
            fields.computeIfAbsent(field, k -> new ArrayList<>()).add(value);
        }
        return this;
    }

    /** Adds a nested message. */
    public SignalProto add(int field, SignalProto message) {
        if (message != null)
            fields.computeIfAbsent(field, k -> new ArrayList<>()).add(message);
        return this;
    }

    public boolean has(int field) {
        return fields.containsKey(field);
    }

    private Object first(int field) {
        List<Object> values = fields.get(field);
        return values == null || values.isEmpty() ? null : values.get(values.size() - 1);
    }

    public long getLong(int field) {
        Object v = first(field);
        return v instanceof Long ? (Long) v : 0;
    }

    public int getInt(int field) {
        return (int) getLong(field);
    }

    public boolean getBool(int field) {
        return getLong(field) != 0;
    }

    /** The bytes of a field, or null when it is absent. */
    public byte[] getBytes(int field) {
        Object v = first(field);
        return v instanceof byte[] ? (byte[]) v : null;
    }

    /** Bytes that are present and not empty, or null: protobuf does not tell the two apart. */
    public byte[] getNonEmptyBytes(int field) {
        byte[] v = getBytes(field);
        return v == null || v.length == 0 ? null : v;
    }

    public String getString(int field) {
        byte[] v = getBytes(field);
        return v == null ? null : new String(v, StandardCharsets.UTF_8);
    }

    public SignalProto getMessage(int field) {
        Object v = first(field);
        if (v instanceof SignalProto)
            return (SignalProto) v;
        return v instanceof byte[] ? parse((byte[]) v) : null;
    }

    public List<SignalProto> getMessages(int field) {
        List<SignalProto> result = new ArrayList<>();
        for (Object v : fields.getOrDefault(field, List.of())) {
            SignalProto m = v instanceof SignalProto ? (SignalProto) v : v instanceof byte[] ? parse((byte[]) v) : null;
            if (m != null)
                result.add(m);
        }
        return result;
    }

    public List<byte[]> getBytesList(int field) {
        List<byte[]> result = new ArrayList<>();
        for (Object v : fields.getOrDefault(field, List.of()))
            if (v instanceof byte[])
                result.add((byte[]) v);
        return result;
    }

    public List<String> getStrings(int field) {
        List<String> result = new ArrayList<>();
        for (byte[] v : getBytesList(field))
            result.add(new String(v, StandardCharsets.UTF_8));
        return result;
    }

    /** The number of the first field present, e.g. the case of a oneof; 0 when empty. */
    public int firstField() {
        return fields.isEmpty() ? 0 : fields.keySet().iterator().next();
    }

    /**
     * The UUID of a service id in its binary form: 16 bytes for an ACI, or 17 bytes for a
     * PNI, the first being its kind. Null when the bytes are not a service id.
     */
    public static UUID toUuid(byte[] serviceId) {
        if (serviceId == null)
            return null;
        int offset;
        if (serviceId.length == 16)
            offset = 0;
        else if (serviceId.length == 17)
            offset = 1;
        else
            return null;
        ByteBuffer b = ByteBuffer.wrap(serviceId, offset, 16);
        return new UUID(b.getLong(), b.getLong());
    }
}
