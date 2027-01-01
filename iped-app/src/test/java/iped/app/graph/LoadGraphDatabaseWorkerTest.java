package iped.app.graph;

import static iped.app.graph.LoadGraphDatabaseWorker.cacheKey;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Map;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import iped.engine.graph.GraphFileWriter;
import iped.engine.graph.GraphTask;

public class LoadGraphDatabaseWorkerTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void removingEvidenceInvalidatesLegacyAndMultiCaseGraphs() throws Exception {
        File csv = new File(folder.newFolder("case"), GraphTask.LEGACY_CSVS_PATH);
        File other = folder.newFolder("other");
        Files.writeString(other.toPath().resolve("nodes.csv"), "other");
        String evidence = "aabbccdd-eeee-4000-9999-112233445566";
        GraphFileWriter writer = new GraphFileWriter(csv, null);
        try (writer) {
            writer.writeNode("PERSON", "userAccount", "alice");
            writer.writeNode("PERSON", "userAccount", "bob");
            writer.writeRelationship("PERSON", "userAccount", "alice", "PERSON", "userAccount", "bob",
                    "message", Map.of("dataSource", evidence, "relId", "35"));
        }
        writer.compressGeneratedCSVFiles();
        String single = cacheKey(csv);
        String multi = cacheKey(csv, other);
        assertEquals(single, cacheKey(csv));
        assertEquals(1, GraphFileWriter.removeDeletedRelationships(evidence, csv));
        assertNotEquals(single, cacheKey(csv));
        assertNotEquals(multi, cacheKey(csv, other));
    }

    @Test
    public void cacheDependsOnContentsEvenWithUnchangedMetadataButNotOnTheSourcePath() throws Exception {
        File first = folder.newFolder("a", "case");
        File second = folder.newFolder("b", "case");
        Path file = Files.writeString(first.toPath().resolve("links.csv"), "one");
        Files.copy(file, second.toPath().resolve("links.csv"));
        String key = cacheKey(first);
        // a case that was moved
        assertEquals(key, cacheKey(second));
        assertNotEquals(key, cacheKey(first, second));
        FileTime time = Files.getLastModifiedTime(file);
        Files.writeString(file, "two");
        Files.setLastModifiedTime(file, time);
        assertNotEquals(key, cacheKey(first));
        assertNotEquals(cacheKey(first, second), cacheKey(second, first));
    }

    @Test
    public void oldGraphsOfTheSameCasesAreRemoved() throws Exception {
        File current = folder.newFolder("iped-multicases", "multicase-abc-key2");
        File previous = folder.newFolder("iped-multicases", "multicase-abc-key1");
        File legacy = folder.newFolder("iped-multicases", "multicase-abc");
        File others = folder.newFolder("iped-multicases", "multicase-abcd-key1");
        File otherLegacy = folder.newFolder("iped-multicases", "multicase-abcd");
        Files.writeString(previous.toPath().resolve("file"), "data");
        LoadGraphDatabaseWorker.deleteOldCaches(current, "multicase-abc");
        assertEquals(java.util.Set.of(current.getName(), others.getName(), otherLegacy.getName()),
                java.util.Set.of(current.getParentFile().list()));
        assertEquals(false, previous.exists() || legacy.exists());
    }

    @Test
    public void oldGraphInUseIsKept() throws Exception {
        File current = folder.newFolder("iped-multicases", "multicase-abc-key2");
        File previous = folder.newFolder("iped-multicases", "multicase-abc-key1");
        File closed = folder.newFolder("iped-multicases", "multicase-abc-key0");
        // as an application that has the previous graph open and one that had another one open
        LoadGraphDatabaseWorker.markInUse(previous);
        Files.writeString(closed.toPath().resolve(LoadGraphDatabaseWorker.IN_USE_LOCK), "");
        LoadGraphDatabaseWorker.deleteOldCaches(current, "multicase-abc");
        assertEquals(java.util.Set.of(current.getName(), previous.getName()),
                java.util.Set.of(current.getParentFile().list()));
    }

    @Test
    public void graphIsCreatedInTheCaseThatHasOnlyItsCsvs() throws Exception {
        File withCsvs = folder.newFolder("case1", "iped");
        assertEquals(true, new File(withCsvs, "graph/csv").mkdirs());
        File complete = folder.newFolder("case2", "iped");
        assertEquals(true, new File(complete, "graph/csv").mkdirs() && new File(complete, "graph/db").mkdirs());
        // of a version with another graph database: the case is not changed
        File legacy = folder.newFolder("case3", "iped");
        assertEquals(true, new File(legacy, "neo4j/csv").mkdirs());
        assertEquals(true, LoadGraphDatabaseWorker.canCreateCaseGraph(withCsvs));
        assertEquals(false, LoadGraphDatabaseWorker.canCreateCaseGraph(complete));
        assertEquals(false, LoadGraphDatabaseWorker.canCreateCaseGraph(legacy));
    }
}
