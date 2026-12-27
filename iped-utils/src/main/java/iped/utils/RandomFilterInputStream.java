/*
 * Copyright 2012-2014, Luis Filipe da Cruz Nassif
 * 
 * This file is part of Indexador e Processador de Evidências Digitais (IPED).
 *
 * IPED is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * IPED is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with IPED.  If not, see <http://www.gnu.org/licenses/>.
 */
package iped.utils;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;

import net.jpountz.lz4.LZ4Compressor;
import net.jpountz.lz4.LZ4Factory;

public class RandomFilterInputStream extends FilterInputStream {

    static LZ4Compressor compressor;
    static int BUF_SIZE = 64 * 1024;
    static int OVERLAP = 1024;
    /** The compression ratio is not computed for streams smaller than this */
    public static final int MIN_SIZE_TO_COMPRESS = BUF_SIZE / 2;
    static int maxCompressedLen;

    byte[] compressed;
    byte[] buf = new byte[BUF_SIZE];
    int pos = 0, count = 0;
    /** The last block was skipped as random data: its end is not kept to start the next one */
    private boolean skipped;

    private double compressRatioSum = 0;
    private long numCompressions = 0;

    static {
        LZ4Factory factory = LZ4Factory.fastestInstance();
        compressor = factory.fastCompressor();
        maxCompressedLen = compressor.maxCompressedLength(BUF_SIZE);
    }

    public RandomFilterInputStream(InputStream in) {
        super(in);
    }

    public Double getCompressRatio() {
        if (numCompressions == 0)
            return null;

        return compressRatioSum / numCompressions;
    }

    @Override
    public int read() throws IOException {
        if (count == -1)
            return -1;
        if (pos < count)
            return buf[pos++] & 0xFF;

        byte[] b = new byte[1];
        int i = 0;
        while (i == 0)
            i = read(b);
        if (i != -1)
            return b[0] & 0xFF;
        else
            return -1;
    }

    @Override
    public int read(byte b[]) throws IOException {
        return read(b, 0, b.length);
    }

    private final float getCompressRatio(byte[] buf, int off, int len) {

        if (compressed == null) {
            compressed = new byte[maxCompressedLen];
        }
        int compressedLength = compressor.compress(buf, off, len, compressed, 0, maxCompressedLen);
        return (float) compressedLength / len;
    }

    private static final boolean isRandom(float compressRatio) {
        return compressRatio > 1;
    }

    public int read(byte b[], int off, int len) throws IOException {

        // a new block is read only when the whole current one was returned, so the
        // blocks do not depend on the sizes of the reads of the caller
        if (pos == count) {
            if (pos == BUF_SIZE) {
                if (skipped) {
                    pos = 0;
                } else {
                    // the end of the block, already returned, is tested again with the next one
                    System.arraycopy(buf, pos - OVERLAP, buf, 0, OVERLAP);
                    pos = OVERLAP;
                }
            }
            skipped = false;

            count = fillBuffer(pos);
            if (count == -1)
                return -1;

            count += pos;

            if (count >= MIN_SIZE_TO_COMPRESS && (pos == 0 || pos == OVERLAP)) {
                float compressRatio = getCompressRatio(buf, 0, count);
                // System.out.println(compressRatio);
                compressRatioSum += compressRatio;
                numCompressions++;

                if (isRandom(compressRatio)) {
                    pos = count;
                    skipped = true;
                    return 0;
                }
            }

        }
        if (count == -1)
            return -1;

        int avail = count - pos;
        int n = (avail < len) ? avail : len;
        System.arraycopy(buf, pos, b, off, n);

        pos += n;

        return n;
    }

    /**
     * Reads from the source until the buffer is full or the source ends. A source
     * may return less bytes than asked for in each read, and the blocks tested must
     * be the same for the same content, whatever the source is.
     *
     * @return the number of bytes read, -1 if the source ended before any byte
     */
    private int fillBuffer(int off) throws IOException {
        int total = 0;
        while (off + total < BUF_SIZE) {
            int read = super.read(buf, off + total, BUF_SIZE - off - total);
            if (read <= 0) {
                if (read == -1 && total == 0) {
                    return -1;
                }
                break;
            }
            total += read;
        }
        return total;
    }

    public boolean marksupported() {
        return false;
    }

    @Override
    public int available() throws IOException {
        int a = super.available();
        int diff = count - pos;

        return diff + a;

    }

    @Override
    public long skip(long n) throws IOException {

        int diff = count - pos;
        if (n > diff) {
            long skiped = super.skip(n - diff);
            pos = count;
            return diff + skiped;
        } else {
            pos += n;
            return n;
        }

    }

    @Override
    public void mark(int mark) {
        super.mark(mark);
    }

    @Override
    public void reset() throws IOException {
        throw new IOException("Mark/Reset not supported"); //$NON-NLS-1$
    }

}
