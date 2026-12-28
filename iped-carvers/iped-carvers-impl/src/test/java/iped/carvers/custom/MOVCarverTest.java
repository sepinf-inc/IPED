package iped.carvers.custom;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.TreeMap;

import org.junit.Before;
import org.junit.Test;

import iped.carvers.api.CarverType;
import iped.carvers.api.Hit;
import iped.data.IItem;
import iped.io.SeekableInputStream;

public class MOVCarverTest {

    private static final long MB = 1 << 20;
    private static final long EVIDENCE_SIZE = 20L << 30;
    private static final long OFFSET = 12345;

    private final TreeMap<Long, byte[]> data = new TreeMap<>();
    private long end;
    private MOVCarver carver;

    @Before
    public void setUp() throws Exception {
        carver = new MOVCarver();
        end = OFFSET;
    }

    /** Evidence with the boxes written so far and zeros in the rest of it. */
    private class SparseStream extends SeekableInputStream {
        private long pos;

        @Override
        public void seek(long pos) {
            this.pos = pos;
        }

        @Override
        public long position() {
            return pos;
        }

        @Override
        public long size() {
            return EVIDENCE_SIZE;
        }

        @Override
        public int read() {
            if (pos >= EVIDENCE_SIZE)
                return -1;
            Map.Entry<Long, byte[]> piece = data.floorEntry(pos);
            long off = piece == null ? Long.MAX_VALUE : pos - piece.getKey();
            pos++;
            return piece == null || off >= piece.getValue().length ? 0 : piece.getValue()[(int) off] & 0xff;
        }
    }

    private void box(String type, long size) {
        data.put(end, ByteBuffer.allocate(4 + type.length()).putInt((int) size).put(ascii(type)).array());
        end += size;
    }

    private void boxWithExtendedSize(String type, String brand, long size) {
        data.put(end, ByteBuffer.allocate(20).putInt(1).put(ascii(type)).putLong(size).put(ascii(brand)).array());
        end += size;
    }

    private static byte[] ascii(String s) {
        return s.getBytes(StandardCharsets.ISO_8859_1);
    }

    private IItem evidence() {
        return (IItem) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { IItem.class },
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getSeekableInputStream":
                            return new SparseStream();
                        case "getLength":
                            return EVIDENCE_SIZE;
                        default:
                            throw new UnsupportedOperationException(method.getName());
                    }
                });
    }

    private Hit hit(String mimeType) {
        for (CarverType type : carver.getCarverTypes()) {
            if (type.getMimeType() != null && type.getMimeType().toString().equals(mimeType)) {
                return new Hit(type.getSignatures().get(0), OFFSET);
            }
        }
        throw new IllegalArgumentException(mimeType);
    }

    private long carvedLength() throws IOException {
        return carver.getLengthFromHit(evidence(), hit("video/mp4"));
    }

    @Test
    public void sumsTheBoxesOfAVideo() throws IOException {
        box("ftypmp42", 32);
        box("moov", 50000);
        box("mdat", 200 * MB);
        assertEquals(32 + 50000 + 200 * MB, carvedLength());
    }

    @Test
    public void acceptsLargeContentWithExtendedSize() throws IOException {
        box("ftypmp42", 32);
        boxWithExtendedSize("mdat", "", 5L << 30);
        box("moov", 50000);
        assertEquals(32 + (5L << 30) + 50000, carvedLength());
    }

    @Test
    public void discardsHugeFtypBox() throws IOException {
        box("ftypmp42", 488 * MB);
        assertEquals(0, carvedLength());
        assertNull(carver.carveFromHeader(evidence(), hit("video/mp4")));
    }

    @Test
    public void discardsHugeFtypBoxOfHeic() throws IOException {
        box("ftypheic", 100 * MB);
        assertNull(carver.carveFromHeader(evidence(), hit("image/heic")));
    }

    @Test
    public void discardsHugeFtypBoxFollowedByAKnownBox() throws IOException {
        box("ftypmp42", 100 * MB);
        box("mdat", 100 * MB);
        assertEquals(0, carvedLength());
    }

    @Test
    public void discardsFtypBoxWithHugeExtendedSize() throws IOException {
        boxWithExtendedSize("ftyp", "mp42", 488 * MB);
        assertEquals(0, carvedLength());
    }

    @Test
    public void ftypLimit() throws IOException {
        box("ftypmp42", 1 << 16);
        box("mdat", MB);
        assertEquals((1 << 16) + MB, carvedLength());
        data.clear();
        end = OFFSET;
        box("ftypmp42", (1 << 16) + 1);
        box("mdat", MB);
        assertEquals(0, carvedLength());
    }
}
