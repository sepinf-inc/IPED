package iped.engine.core;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.BitSet;
import java.util.HashMap;
import java.util.Map;

import iped.data.IItem;
import iped.engine.task.index.IndexItem;
import iped.utils.HashValue;

/**
 * Saves the ids of the items that have other items below them. An item can be in
 * the index before the ones above it (folders still in the queue, containers
 * being expanded), and its parentIds property has the ids of all of them. When
 * the processing is resumed, they must get the same ids again.
 */
public class ParentIds {

    private static final String FILE = "data/parentIds.dat";

    private static final int TRACK_ID_SIZE = 16;
    private static final int RECORD_SIZE = TRACK_ID_SIZE + Integer.BYTES;

    private final File file;
    private final BitSet added = new BitSet();
    private final ByteArrayOutputStream notSaved = new ByteArrayOutputStream();

    public ParentIds(File output) {
        this.file = new File(output, FILE);
    }

    /**
     * Must be called before the item is added to the queue, so all items above it
     * are known when it is in the index.
     */
    public synchronized void addParentOf(IItem item) {
        Integer id = item.getParentId();
        String trackId = (String) item.getExtraAttribute(IndexItem.PARENT_TRACK_ID);
        if (id == null || trackId == null || added.get(id)) {
            return;
        }
        added.set(id);
        byte[] bytes = new HashValue(trackId).getBytes();
        notSaved.write(bytes, 0, bytes.length);
        notSaved.writeBytes(ByteBuffer.allocate(Integer.BYTES).putInt(id).array());
    }

    /**
     * Must be called between prepareCommit() and commit() of the index, so the ids
     * of all items above the ones in the commit are saved.
     */
    public synchronized void commit() throws IOException {
        if (notSaved.size() == 0) {
            return;
        }
        try (RandomAccessFile out = new RandomAccessFile(file, "rw")) {
            // the last record is incomplete if the processing was killed here before
            out.seek(out.length() / RECORD_SIZE * RECORD_SIZE);
            out.write(notSaved.toByteArray());
            out.getFD().sync();
        }
        notSaved.reset();
    }

    /**
     * @return the saved ids by the trackId of their items
     */
    public Map<HashValue, Integer> load() throws IOException {
        Map<HashValue, Integer> ids = new HashMap<>();
        if (!file.exists()) {
            return ids;
        }
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(file)))) {
            for (long i = file.length() / RECORD_SIZE; i > 0; i--) {
                ids.put(new HashValue(in.readNBytes(TRACK_ID_SIZE)), in.readInt());
            }
        }
        return ids;
    }

    public void delete() throws IOException {
        Files.deleteIfExists(file.toPath());
    }
}
