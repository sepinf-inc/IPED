package iped.parsers.whatsapp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.Date;

import org.junit.Test;

import iped.parsers.whatsapp.EditedMessageVersions.Candidate;

/**
 * Previous versions of edited messages, with the copies of the record found in an experiment: a message sent and
 * edited three times, with the database pulled after each step.
 */
public class EditedMessageVersionsTest {

    private static final long ID = 560;
    private static final long TIME = 1700000000000L;
    private static final String KEY1 = "KEY1", KEY2 = "KEY2", KEY3 = "KEY3";

    private static Message message(long id, String key, String text, long time) {
        Message m = new Message();
        m.setId(id);
        m.setUuid(key);
        m.setData(text);
        m.setFromMe(true);
        m.setTimeStamp(new Date(time));
        return m;
    }

    private static Candidate candidate(long id, String key, String text, boolean fromWal, long offset) {
        return new Candidate(id, true, TIME, key, text, fromWal, offset);
    }

    @Test
    public void testVersionsFromDatabaseAndWal() {
        Message active = message(ID, KEY3, "V3", TIME);
        EditedMessageVersions versions = new EditedMessageVersions();
        versions.addActive(active, KEY1);
        versions.addActive(message(561, "OTHER", "other", TIME + 1), null);

        // older frames of the page in the WAL, with each status the version had
        assertTrue(versions.addCandidate(candidate(ID, KEY2, "V2", true, 200)));
        assertTrue(versions.addCandidate(candidate(ID, KEY2, "V2", true, 100)));
        // page of the database file, not yet overwritten by a checkpoint
        assertTrue(versions.addCandidate(candidate(ID, KEY1, "V1", false, 3000)));
        // copies of the current version are not previous versions
        assertFalse(versions.addCandidate(candidate(ID, KEY3, "V3", true, 300)));
        // a deleted message of the chat
        assertFalse(versions.addCandidate(new Candidate(0, true, TIME + 5, "DELETED", "deleted", true, 400)));

        assertTrue(active.getPreviousVersions().isEmpty());
        versions.apply();
        assertEquals(Arrays.asList("V1", "V2"), active.getPreviousVersions());
    }

    @Test
    public void testOriginalFirst() {
        // the original version was found after the other one
        Message active = message(ID, KEY3, "V3", TIME);
        EditedMessageVersions versions = new EditedMessageVersions();
        versions.addActive(active, KEY1);
        assertTrue(versions.addCandidate(candidate(ID, KEY2, "V2", true, 100)));
        assertTrue(versions.addCandidate(candidate(ID, KEY1, "V1", true, 500)));
        versions.apply();
        assertEquals(Arrays.asList("V1", "V2"), active.getPreviousVersions());
    }

    @Test
    public void testRecordWithoutId() {
        // the id of a carved record may be overwritten
        Message active = message(ID, KEY3, "V3", TIME);
        EditedMessageVersions versions = new EditedMessageVersions();
        versions.addActive(active, KEY1);
        assertTrue(versions.addCandidate(candidate(0, KEY1, "V1", false, 100)));
        assertTrue(versions.addCandidate(candidate(123456, KEY2, "V2", true, 100)));
        versions.apply();
        assertEquals(Arrays.asList("V1", "V2"), active.getPreviousVersions());
    }

    @Test
    public void testNotAVersion() {
        Message edited = message(ID, KEY3, "V3", TIME);
        Message notEdited = message(561, "OTHER", "other", TIME + 1);
        EditedMessageVersions versions = new EditedMessageVersions();
        versions.addActive(edited, KEY1);
        versions.addActive(notEdited, null);

        // same id, but it is the record of another message (e.g. the id was reused or it is a wrong value)
        assertFalse(versions.addCandidate(new Candidate(ID, true, TIME + 9, "X", "x", true, 1)));
        assertFalse(versions.addCandidate(new Candidate(ID, false, TIME, "X", "x", true, 1)));
        // same time of a message that was not edited and has another id
        assertFalse(versions.addCandidate(new Candidate(0, true, TIME + 1, "X", "x", true, 1)));
        // same text of the current version and empty text: nothing to show, but they are not deleted messages
        assertTrue(versions.addCandidate(candidate(ID, KEY2, "V3", true, 1)));
        assertTrue(versions.addCandidate(candidate(ID, KEY2, "", true, 2)));
        assertTrue(versions.addCandidate(candidate(ID, KEY2, null, true, 3)));

        versions.apply();
        assertEquals(Collections.emptyList(), edited.getPreviousVersions());
        assertEquals(Collections.emptyList(), notEdited.getPreviousVersions());
    }

    @Test
    public void testMediaCaption() {
        Message active = message(ID, KEY2, null, TIME);
        active.setMediaCaption("caption 2");
        EditedMessageVersions versions = new EditedMessageVersions();
        versions.addActive(active, KEY1);
        assertTrue(versions.addCandidate(candidate(ID, KEY1, "caption 1", false, 1)));
        assertTrue(versions.addCandidate(candidate(ID, KEY1, "caption 2", true, 1)));
        versions.apply();
        assertEquals(Arrays.asList("caption 1"), active.getPreviousVersions());
    }
}
