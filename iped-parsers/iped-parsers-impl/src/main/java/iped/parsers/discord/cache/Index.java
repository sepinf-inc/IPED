package iped.parsers.discord.cache;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

import org.apache.poi.hpsf.Filetime;
import org.apache.poi.util.LittleEndianByteArrayInputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.common.collect.ImmutableList;

import iped.data.IItemReader;
import iped.parsers.browsers.chrome.ChromeCacheException;
import iped.parsers.discord.cache.CacheAddr.InputStreamNotAvailable;

/**
 * 
 * Class referring to the index file <br />
 * <b>Magic Number:</b> C3CA03C1 <br />
 * <b>Version:</b> 01000200
 * 
 * @author Campanini
 * 
 *
 */
public class Index {

    private static Logger logger = LoggerFactory.getLogger(Index.class);

    static private final long MAGIC_NUMBER_LE = 0xC103CAC3l; // magic number in little endian
    static private final List<Long> supportedVersions = ImmutableList.of(0x00020001l, 0x00030000l);

    private final long magicNumber;
    private final long version;
    private final int entriesCont;
    private long bytesCont;
    private final int lastFile;
    private final int id;
    private final CacheAddr stats;
    private final int tableLength;
    private final int crash;
    private final int experiment;
    private final Date createTime;
    private final int[] padding = new int[52];
    private int[] pad1 = new int[2];
    private int filled;
    private int[] sizes = new int[5];
    private CacheAddr[] heads = new CacheAddr[5];
    private CacheAddr[] tails = new CacheAddr[5];
    private CacheAddr transaction;
    private int operation;
    private int operation_list;
    private int[] pad2 = new int[7];
    private List<CacheEntry> lst = new ArrayList<>();

    public long getMagicNumber() {
        return magicNumber;
    }

    public long getVersion() {
        return version;
    }

    public int getEntriesCont() {
        return entriesCont;
    }

    public long getBytesCont() {
        return bytesCont;
    }

    public int getLastFile() {
        return lastFile;
    }

    public int getId() {
        return id;
    }

    public CacheAddr getStats() {
        return stats;
    }

    public int getTableLength() {
        return tableLength;
    }

    public int getCrash() {
        return crash;
    }

    public int getExperiment() {
        return experiment;
    }

    public Date getCreateTime() {
        return createTime;
    }

    public int[] getPadding() {
        return padding;
    }

    public int[] getPad1() {
        return pad1;
    }

    public int getFilled() {
        return filled;
    }

    public int[] getSizes() {
        return sizes;
    }

    public CacheAddr[] getHeads() {
        return heads;
    }

    public CacheAddr[] getTails() {
        return tails;
    }

    public CacheAddr getTransaction() {
        return transaction;
    }

    public int getOperation() {
        return operation;
    }

    public int getOperation_list() {
        return operation_list;
    }

    public int[] getPad2() {
        return pad2;
    }

    public List<CacheEntry> getLst() {
        return lst;
    }

    public void setLst(List<CacheEntry> lst) {
        this.lst = lst;
    }

    public Index(InputStream is, String path, List<IItemReader> dataFiles, List<IItemReader> externalFiles) throws IOException, ChromeCacheException {

        magicNumber = readUnsignedInt(is);

        if (magicNumber != MAGIC_NUMBER_LE) {
            throw new ChromeCacheException("Invalid index magic number:" + magicNumber);
        }

        version = readUnsignedInt(is);

        if (!supportedVersions.contains(version)) {
            throw new ChromeCacheException("Unsupported index version number:" + version);
        }

        entriesCont = read4bytes(is);
        bytesCont = read4bytes(is);
        lastFile = read4bytes(is);
        id = read4bytes(is);
        stats = new CacheAddr(readUnsignedInt(is));
        tableLength = read4bytes(is);
        crash = read4bytes(is);
        experiment = read4bytes(is);
        createTime = readDate(is);

        if (version == 0x00030000l) {
            bytesCont = read8bytes(is);
        }

        for (int i = 0; i < 50; i++) {
            padding[i] = (int) readUnsignedInt(is);
        }

        pad1 = new int[2];
        pad1[0] = (int) readUnsignedInt(is);
        pad1[1] = (int) readUnsignedInt(is);
        filled = read4bytes(is);
        sizes = new int[5];
        for (int i = 0; i < 5; i++) {
            sizes[i] = read4bytes(is);
        }

        heads = new CacheAddr[5];
        for (int i = 0; i < 5; i++) {
            heads[i] = new CacheAddr(readUnsignedInt(is));
        }
        tails = new CacheAddr[5];
        for (int i = 0; i < 5; i++) {
            tails[i] = new CacheAddr(readUnsignedInt(is));
        }
        transaction = new CacheAddr(readUnsignedInt(is));
        operation = read4bytes(is);
        operation_list = read4bytes(is);
        pad2 = new int[7];
        for (int i = 0; i < 7; i++) {
            pad2[i] = read4bytes(is);
        }

        int tsize = 0x10000;

        if (tableLength > 0) {
            tsize = tableLength;
        }

        CacheAddr table[] = new CacheAddr[tsize];

        for (int i = 0; i < tsize; i++) {
            table[i] = new CacheAddr(readUnsignedInt(is));
        }

        int validEntryCount = 0;
        for (CacheAddr ea : table) {
            try (InputStream eaIS = ea.getInputStream(dataFiles, externalFiles, null)) {
                validEntryCount++;
                CacheEntry ce = new CacheEntry(eaIS, dataFiles, externalFiles);
                lst.add(ce);
                while (ce.getNextEntry().getAddress() != 0) {
                    CacheAddr na = ce.getNextEntry();
                    try (InputStream naIS = na.getInputStream(dataFiles, externalFiles, null)) {
                        ce = new CacheEntry(naIS, dataFiles, externalFiles);
                        lst.add(ce);
                    } catch (EOFException e) {
                        logger.warn("Entry in cache truncated or invalid.");
                        break;// avoid potential infinite loop
                    } catch (Exception e) {
                        e.printStackTrace(); 
                        break;
                    }
                }
            } catch (InputStreamNotAvailable e) {
                continue;
            } catch (EOFException e) {
                logger.warn("Entry in cache truncated or invalid.");
            } catch (Exception e) {
                logger.warn("Exception reading CacheEntry of Discord Index " + path, e);
            }
        }
        if (validEntryCount != entriesCont) {
            System.out.println();

        }
    }

    public static int read2bytes(InputStream is) throws IOException {
        return (is.read() + (is.read() << 8));
    }

    public static int read4bytes(InputStream is) throws IOException {
        return read2bytes(is) | (read2bytes(is) << 16);
    }

    public static long readUnsignedInt(InputStream is) throws IOException {
        byte[] b = is.readNBytes(4);
        if (b.length < 4) {
            throw new IOException("End of InputStream reached.");
        }
        ByteBuffer bb = ByteBuffer.wrap(b);
        bb.order(ByteOrder.LITTLE_ENDIAN);
        return Integer.toUnsignedLong(bb.getInt());
    }

    public static long read8bytes(InputStream is) throws IOException {
        byte b[] = is.readNBytes(8);
        if (b.length < 8) {
            throw new IOException("End of InputStream reached.");
        }
        return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).getLong();
    }

    public static Date readDate(InputStream is) throws IOException {
        byte buf[] = is.readNBytes(8);
        if (buf.length < 8) {
            throw new IOException("End of InputStream reached.");
        }
        long timestamp = new LittleEndianByteArrayInputStream(buf).readLong();
        return Filetime.filetimeToDate(timestamp * 10);
    }

}
