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
    public void cacheDependsOnSourcePathAndContentsEvenWithUnchangedMetadata() throws Exception {
        File first = folder.newFolder("a", "case");
        File second = folder.newFolder("b", "case");
        Path file = Files.writeString(first.toPath().resolve("links.csv"), "one");
        Files.copy(file, second.toPath().resolve("links.csv"));
        String key = cacheKey(first);
        assertNotEquals(key, cacheKey(second));
        FileTime time = Files.getLastModifiedTime(file);
        Files.writeString(file, "two");
        Files.setLastModifiedTime(file, time);
        assertNotEquals(key, cacheKey(first));
    }
}
