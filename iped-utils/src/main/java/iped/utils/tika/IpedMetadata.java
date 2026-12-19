package iped.utils.tika;

import java.util.List;
import java.util.Map;

import org.apache.tika.metadata.writelimiter.MetadataWriteLimiter;

/**
 * Metadata that can set many values of a field at once. Tika's Metadata adds
 * values one by one, copying all values of the field each time, which is slow
 * for fields with many values.
 *
 * @author Patrick Dalla Bernardina
 */
public class IpedMetadata extends SyncMetadata {

    private static final long serialVersionUID = 1L;

    /**
     * Same as Tika's default write limiter, except when there are values to be set
     * at once, which only happens inside {@link IpedMetadata#set(String, List)}.
     */
    private static class BulkWriteLimiter implements MetadataWriteLimiter {

        private static final long serialVersionUID = 1L;

        private String[] pendingValues;

        @Override
        public void add(String field, String value, Map<String, String[]> data) {
            String[] values = data.get(field);
            if (values == null) {
                set(field, value, data);
            } else if (value != null) {
                String[] newValues = new String[values.length + 1];
                System.arraycopy(values, 0, newValues, 0, values.length);
                newValues[values.length] = value;
                data.put(field, newValues);
            }
        }

        @Override
        public void set(String field, String value, Map<String, String[]> data) {
            if (pendingValues != null) {
                data.put(field, pendingValues);
            } else if (value != null) {
                data.put(field, new String[] { value });
            } else {
                // legacy behavior -- remove the field if value is null
                data.remove(field);
            }
        }
    }

    private final BulkWriteLimiter limiter;

    public IpedMetadata() {
        this(new BulkWriteLimiter());
    }

    private IpedMetadata(BulkWriteLimiter limiter) {
        // Tika only takes the write limiter in the constructor
        super(limiter);
        this.limiter = limiter;
    }

    /**
     * Sets all values of a field at once, replacing its current values.
     */
    public synchronized void set(String name, List<String> values) {
        if (values.isEmpty()) {
            remove(name);
            return;
        }
        limiter.pendingValues = values.toArray(new String[0]);
        try {
            set(name, limiter.pendingValues[0]);
        } finally {
            limiter.pendingValues = null;
        }
    }

}
