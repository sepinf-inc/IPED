package iped.parsers.database;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import com.healthmarketscience.jackcess.util.OleBlob;

/**
 * Pictures in OLE fields of MS Access that were pasted from the clipboard. They
 * have no file header, so they wouldn't be recognized without the one that is
 * added here.
 */
class MSAccessPicture {

    // kind, width and height of a metafile
    private static final int METAFILE_SIZE_LENGTH = 8;
    private static final int ANISOTROPIC = 8;

    // the description of a bitmap, with the kind of its pixels
    private static final int BITMAP_INFO_LENGTH = 40;
    private static final int PIXELS_WITH_MASKS = 3;

    private MSAccessPicture() {
    }

    /**
     * Returns the picture with its header, or any other file as it is. Nothing is
     * copied, because it can be large.
     */
    static InputStream open(OleBlob.OtherContent file) throws IOException {
        InputStream stream = file.getStream();
        byte[] header = new byte[0];
        if (file.getTypeName().equals("METAFILEPICT") && file.length() > METAFILE_SIZE_LENGTH) {
            header = getMetafileHeader(readNumbers(stream, METAFILE_SIZE_LENGTH));
        } else if (file.getTypeName().equals("DIB") && file.length() > BITMAP_INFO_LENGTH) {
            header = getBitmapHeader(readNumbers(file.getStream(), BITMAP_INFO_LENGTH), file.length());
        }
        return new SequenceInputStream(new ByteArrayInputStream(header), stream);
    }

    private static ByteBuffer readNumbers(InputStream stream, int length) throws IOException {
        return ByteBuffer.wrap(stream.readNBytes(length)).order(ByteOrder.LITTLE_ENDIAN);
    }

    /**
     * The size stands before the WMF file. Without it in the header, the picture
     * would be distorted.
     */
    private static byte[] getMetafileHeader(ByteBuffer size) {
        if (size.getShort(0) != ANISOTROPIC) {
            return new byte[0];
        }
        ByteBuffer header = ByteBuffer.allocate(22).order(ByteOrder.LITTLE_ENDIAN).putInt(0x9ac6cdd7)
                .putShort((short) 0);
        // from 0, 0 to width, height, in hundredths of a millimeter
        header.putInt(0).putShort(size.getShort(2)).putShort(size.getShort(4)).putShort((short) 2540).putInt(0);
        short checksum = 0;
        for (int i = 0; i < header.position(); i += 2) {
            checksum ^= header.getShort(i);
        }
        return header.putShort(checksum).array();
    }

    private static byte[] getBitmapHeader(ByteBuffer info, long pictureLength) {
        int infoLength = info.getInt(0);
        if (infoLength < BITMAP_INFO_LENGTH) {
            // of OS/2, not used in the clipboard of Windows
            return new byte[0];
        }
        int bitsPerPixel = info.getShort(14);
        // three numbers for red, green and blue
        int masksLength = infoLength == BITMAP_INFO_LENGTH && info.getInt(16) == PIXELS_WITH_MASKS ? 12 : 0;
        int colors = info.getInt(32);
        if (colors == 0 && bitsPerPixel <= 8) {
            colors = 1 << bitsPerPixel;
        }
        ByteBuffer header = ByteBuffer.allocate(14).order(ByteOrder.LITTLE_ENDIAN);
        header.put((byte) 'B').put((byte) 'M').putInt(header.capacity() + (int) pictureLength).putInt(0);
        // the place of the first pixel
        header.putInt(header.capacity() + infoLength + masksLength + 4 * colors);
        return header.array();
    }

}
