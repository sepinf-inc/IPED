package iped.parsers.whatsapp;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Previous versions of edited messages. WhatsApp only keeps the current text of an edited message, but older copies
 * of its record may still be in the database file and in the WAL frames, where they are found when recovering deleted
 * records. An edit keeps the record id and its times and changes the message key and the text, so these copies would
 * be taken as deleted messages.
 */
public class EditedMessageVersions {

    /** A recovered copy of a message record. */
    public static class Candidate {
        private final long id;
        private final boolean fromMe;
        private final long timestamp;
        private final String key;
        private final String text;
        private final boolean fromWal;
        private final long offset;

        public Candidate(long id, boolean fromMe, long timestamp, String key, String text, boolean fromWal, long offset) {
            this.id = id;
            this.fromMe = fromMe;
            this.timestamp = timestamp;
            this.key = key;
            this.text = text;
            this.fromWal = fromWal;
            this.offset = offset;
        }
    }

    private final Map<Long, Message> activeById = new HashMap<>();
    private final Map<String, Message> activeByOriginalKey = new HashMap<>();
    private final Map<String, Message> editedByTime = new HashMap<>();
    private final Map<Message, String> originalKeys = new HashMap<>();
    private final Map<Message, List<Candidate>> candidates = new HashMap<>();

    /**
     * Adds an active message of the chat.
     *
     * @param originalKey
     *            key the message had before its first edit, or null if it is unknown or the message is not edited
     */
    public void addActive(Message m, String originalKey) {
        if (m.getId() > 0) {
            activeById.put(m.getId(), m);
        }
        if (originalKey != null && !originalKey.isEmpty()) {
            activeByOriginalKey.put(originalKey, m);
            originalKeys.put(m, originalKey);
            if (m.getTimeStamp() != null) {
                editedByTime.put(m.isFromMe() + ":" + m.getTimeStamp().getTime(), m);
            }
        }
    }

    /**
     * Checks if a recovered record is a previous version of an active message of the chat. If so, it is kept to be
     * added to that message by {@link #apply()}.
     *
     * @return true if the record is a copy of an active message, so it is not a deleted message
     */
    public boolean addCandidate(Candidate c) {
        Message active = activeById.get(c.id);
        if (active == null || !sameRecord(active, c)) {
            // the id of a carved record may be overwritten: the key before the first edit also identifies it
            active = c.key == null ? null : activeByOriginalKey.get(c.key);
            if (active == null || !sameRecord(active, c)) {
                // other versions: an edit does not change the sender and the time of the message
                active = editedByTime.get(c.fromMe + ":" + c.timestamp);
                if (active == null) {
                    return false;
                }
            }
        }
        if (Objects.equals(active.getUuid(), c.key)) {
            // current version of the message
            return false;
        }
        candidates.computeIfAbsent(active, k -> new ArrayList<>()).add(c);
        return true;
    }

    private static boolean sameRecord(Message active, Candidate c) {
        return active.isFromMe() == c.fromMe && active.getTimeStamp() != null && active.getTimeStamp().getTime() == c.timestamp;
    }

    /**
     * Sets the previous versions found in their messages: the distinct texts that differ from the current one. The
     * original text comes first, when it is identified. The order of the other ones is the order they were written
     * to the files (database before the WAL), which usually is the order of the edits but it is not guaranteed.
     */
    public void apply() {
        for (Map.Entry<Message, List<Candidate>> entry : candidates.entrySet()) {
            Message active = entry.getKey();
            String originalKey = originalKeys.get(active);
            List<Candidate> list = entry.getValue();
            list.sort(Comparator.comparing((Candidate c) -> !Objects.equals(c.key, originalKey))
                    .thenComparing(c -> c.fromWal).thenComparingLong(c -> c.offset));
            Set<String> texts = new LinkedHashSet<>();
            for (Candidate c : list) {
                if (c.text != null && !c.text.isBlank() && !c.text.equals(active.getData()) && !c.text.equals(active.getMediaCaption())) {
                    texts.add(c.text);
                }
            }
            texts.forEach(active::addPreviousVersion);
        }
        candidates.clear();
    }
}
