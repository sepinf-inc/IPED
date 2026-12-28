package iped.engine.webapi;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.ws.rs.WebApplicationException;

import org.apache.lucene.analysis.standard.StandardAnalyzer;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field.Store;
import org.apache.lucene.document.NumericDocValuesField;
import org.apache.lucene.document.StringField;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.store.FSDirectory;
import org.json.simple.JSONArray;
import org.json.simple.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import iped.engine.config.AnalysisConfig;
import iped.engine.config.CategoryConfig;
import iped.engine.config.Configuration;
import iped.engine.config.ConfigurationManager;
import iped.engine.config.IndexTaskConfig;
import iped.engine.data.IPEDMultiSource;
import iped.engine.data.IPEDSource;
import iped.engine.task.index.IndexItem;
import iped.engine.task.index.MissingDataSourceTest.DialogDetector;
import iped.engine.webapi.json.SourceJSON;
import iped.utils.FileInputStreamFactory;
import iped.utils.UTF8Properties;

/**
 * Opens cases as the web API does, with an item whose evidence was moved: the
 * request must return 404, and no dialog can be opened in the server.
 */
public class SourcesMissingEvidenceTest {

    private static final String CONTENT = "content";
    private static final int MISSING = 1;
    private static final int ACCESSIBLE = 2;

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private final DialogDetector dialog = new DialogDetector();

    private Object oldConfigManager;
    private boolean oldLoaded;
    private IPEDMultiSource oldMultiSource;
    private Map<Integer, String> oldIntToString;
    private Map<String, Integer> oldStringToInt;
    private Map<String, String> oldPathToStringID;

    private static Field field(Class<?> clazz, String name) throws Exception {
        Field field = clazz.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static AtomicBoolean configurationLoaded() throws Exception {
        return (AtomicBoolean) field(Configuration.class, "loaded").get(null);
    }

    @Before
    public void setUp() throws Exception {
        oldMultiSource = Sources.multiSource;
        oldIntToString = Sources.sourceIntToString;
        oldStringToInt = Sources.sourceStringToInt;
        oldPathToStringID = Sources.sourcePathToStringID;
        Sources.multiSource = null;

        // only the configuration needed to open a case, instead of the one of the case
        oldLoaded = configurationLoaded().getAndSet(true);
        Field singleton = field(ConfigurationManager.class, "singleton");
        oldConfigManager = singleton.get(null);
        singleton.set(null, null);
        ConfigurationManager config = ConfigurationManager.createInstance(null);
        config.addObject(new AnalysisConfig());
        IndexTaskConfig indexConfig = new IndexTaskConfig();
        indexConfig.processProperties(new UTF8Properties());
        config.addObject(indexConfig);
        CategoryConfig categories = new CategoryConfig();
        categories.setConfiguration("{\"name\": \"Categories\"}");
        config.addObject(categories);

        dialog.install();
    }

    @After
    public void tearDown() throws Exception {
        dialog.uninstall();
        if (Sources.multiSource != null) {
            for (IPEDSource source : Sources.multiSource.getAtomicSources()) {
                source.close();
            }
        }
        Sources.multiSource = oldMultiSource;
        Sources.sourceIntToString = oldIntToString;
        Sources.sourceStringToInt = oldStringToInt;
        Sources.sourcePathToStringID = oldPathToStringID;
        field(ConfigurationManager.class, "singleton").set(null, oldConfigManager);
        configurationLoaded().set(oldLoaded);
    }

    private static Document document(int id, Path evidence) {
        Document doc = new Document();
        doc.add(new StringField(IndexItem.ID, String.valueOf(id), Store.YES));
        doc.add(new NumericDocValuesField(IndexItem.ID, id));
        doc.add(new StringField(IndexItem.NAME, "file.txt", Store.YES));
        doc.add(new StringField(IndexItem.LENGTH, String.valueOf(CONTENT.length()), Store.YES));
        doc.add(new StringField(IndexItem.ID_IN_SOURCE, "file.txt", Store.YES));
        doc.add(new StringField(IndexItem.SOURCE_PATH, evidence.toString(), Store.YES));
        doc.add(new StringField(IndexItem.SOURCE_DECODER, FileInputStreamFactory.class.getName(), Store.YES));
        return doc;
    }

    private File createCase(String name) throws Exception {
        File caseDir = tmp.newFolder(name);
        Path index = caseDir.toPath().resolve(IPEDSource.MODULE_DIR).resolve(IPEDSource.INDEX_DIR);
        Files.createDirectories(index);
        Path evidence = tmp.newFolder(name + "-evidence").toPath();
        Files.writeString(evidence.resolve("file.txt"), CONTENT);
        try (FSDirectory dir = FSDirectory.open(index);
                IndexWriter writer = new IndexWriter(dir, new IndexWriterConfig(new StandardAnalyzer()))) {
            writer.addDocument(document(MISSING, tmp.getRoot().toPath().resolve(name + "-moved")));
            writer.addDocument(document(ACCESSIBLE, evidence));
        }
        return caseDir;
    }

    /** Opens the cases with init(). */
    @SuppressWarnings("unchecked")
    private void init(File... cases) throws Exception {
        JSONArray sources = new JSONArray();
        for (File caseDir : cases) {
            JSONObject source = new JSONObject();
            source.put("id", caseDir.getName());
            source.put("path", caseDir.toString());
            sources.add(source);
        }
        File file = tmp.newFile("sources.json");
        Files.writeString(file.toPath(), sources.toJSONString());
        Sources.init(file.toString());
    }

    private void assertMissingEvidenceDoesNotBlock(String sourceID) throws Exception {
        assertEquals(200, new Content().content(sourceID, ACCESSIBLE).getStatus());
        try {
            new Content().content(sourceID, MISSING);
            fail("expected WebApplicationException");
        } catch (WebApplicationException e) {
            assertEquals(404, e.getResponse().getStatus());
            assertTrue(e.getResponse().getEntity().toString().startsWith("content not found: " + MISSING));
        }
        assertFalse("a dialog was opened", dialog.wasAsked(0, TimeUnit.SECONDS));
    }

    // the timeout is needed because a dialog blocks the request until it is answered

    @Test(timeout = 30000)
    public void sourceOpenedByInit() throws Exception {
        init(createCase("case1"));
        assertMissingEvidenceDoesNotBlock("case1");
    }

    @Test(timeout = 30000)
    public void sourceOpenedByAddSource() throws Exception {
        init(createCase("case1"));
        SourceJSON source = new SourceJSON();
        source.setId("case2");
        source.setPath(createCase("case2").toString());
        assertEquals(200, Sources.addSource(source).getStatus());
        assertMissingEvidenceDoesNotBlock("case2");
    }
}
