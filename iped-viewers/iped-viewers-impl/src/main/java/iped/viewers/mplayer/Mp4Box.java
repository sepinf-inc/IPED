package iped.viewers.mplayer;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/**
 * A box of an MP4, MOV or 3GP file.
 *
 * @param start
 *            where it begins, with its size and its type.
 * @param content
 *            where what is in it begins.
 * @param end
 *            that of what has it, if the file was cut or it is damaged.
 */
record Mp4Box(String type, long start, long content, long end) {

    /**
     * Bytes to be read to know a box.
     */
    static final int HEADER = 16;

    /**
     * @param header
     *            the first bytes of the box, less than those at the end of the file.
     * @param limit
     *            where what has the box ends.
     * @return null if there is no box.
     */
    static Mp4Box read(byte[] header, long position, long limit) {
        if (header.length < 8 || position + 8 > limit) {
            return null;
        }
        ByteBuffer buffer = ByteBuffer.wrap(header);
        long length = buffer.getInt() & 0xFFFFFFFFL;
        int headerLength = 8;
        if (length == 1 && header.length >= HEADER) {
            length = buffer.getLong(8);
            headerLength = HEADER;
        } else if (length == 0) {
            length = limit - position;
        }
        return length < headerLength ? null
                : new Mp4Box(new String(header, 4, 4, StandardCharsets.ISO_8859_1), position, position + headerLength,
                        position + Math.min(length, limit - position));
    }
}
