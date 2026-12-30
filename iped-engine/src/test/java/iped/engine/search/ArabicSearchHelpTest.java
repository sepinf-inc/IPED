package iped.engine.search;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;

import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field.Store;
import org.apache.lucene.document.IntPoint;
import org.apache.lucene.document.LongPoint;
import org.apache.lucene.document.StoredField;
import org.apache.lucene.document.StringField;
import org.apache.lucene.document.TextField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.junit.Test;
import org.w3c.dom.Element;

import iped.data.IIPEDSource;
import iped.engine.config.ConfigurationManager;
import iped.engine.config.IndexTaskConfig;
import iped.engine.lucene.analysis.AppAnalyzer;
import iped.parsers.util.MetadataUtil;
import iped.properties.BasicProps;
import iped.properties.ExtraProperties;
import iped.utils.UTF8Properties;

public class ArabicSearchHelpTest {
    @Test
    public void searchExamplesFromArabicHelp() throws Exception {
        // IPED caches translations and index configuration for the life of the JVM.
        // Use an argument file because the Windows test classpath can exceed 32K.
        Path args = Files.createTempFile("iped-arabic-help", ".args");
        try {
            String classpath = System.getProperty("java.class.path").replace(File.separatorChar, '/');
            Files.writeString(args, "-cp\n\"" + classpath + "\"\n");
            Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-Diped-locale=ar", "-Duser.language=en", "@" + args, getClass().getName()).inheritIO().start();
            assertEquals("Arabic search examples", 0, process.waitFor());
        } finally {
            Files.deleteIfExists(args);
        }
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.isDirectory(Path.of("iped-app")) ? Path.of("") : Path.of("..");
        Path help = root.resolve("iped-app/resources/root/help/Help_ar.htm");
        var factory = DocumentBuilderFactory.newDefaultInstance();
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        var examples = factory.newDocumentBuilder().parse(help.toFile()).getElementsByTagName("li");
        Map<String, String> expected = new HashMap<>();
        expected.put("term", "A");
        expected.put("single", "BC");
        expected.put("prefix", "ABCD");
        expected.put("fuzzy", "AB");
        expected.put("phrase", "A");
        expected.put("implicit", "ABCD");
        expected.put("or", "ABCD");
        expected.put("and", "ABD");
        expected.put("minus", "A");
        expected.put("not", "A");
        expected.put("group", "BC");
        expected.put("near", "AB");
        expected.put("minimum", "ABCD");
        expected.put("regex", "A");
        expected.put("name", "B");
        expected.put("extension", "C");
        expected.put("subject", "C");
        expected.put("category", "AE");
        expected.put("yes", "BD");
        expected.put("no", "AC");
        expected.put("size", "CD");
        expected.put("exclusive", "B");
        expected.put("width", "BC");
        expected.put("modified", "BC");

        var properties = new UTF8Properties();
        properties.setProperty("convertCharsToLowerCase", "true");
        properties.setProperty("convertCharsToAscii", "true");
        var config = new IndexTaskConfig();
        config.processProperties(properties);
        ConfigurationManager.createInstance(null).addObject(config);
        MetadataUtil.setMetadataType(BasicProps.LENGTH, Long.class);
        MetadataUtil.setMetadataType("image:Width", Integer.class);
        try (Analyzer analyzer = AppAnalyzer.get(); var dir = new ByteBuffersDirectory();
                var writer = new IndexWriter(dir, new IndexWriterConfig(analyzer))) {
            add(writer, "A", "عقد عمر سالم رشوة Salim inv123 إيصال طلب شراء", "report.docx", "docx", false, 1000, 0,
                    "2015-01-30T23:59:59Z");
            add(writer, "B", "عقده عمر بن سالم رشوة دفعة Salem inv1234", "إيصال.jpg", "jpg", true, 1001, 1,
                    "2015-01-31T00:00:00Z");
            add(writer, "C", "عقدت سالم علي دفعة", "mail.eml", "eml", false, 5000, 5000,
                    "2015-03-31T12:59:59Z");
            add(writer, "D", "عقدين عمر واحد اثنان ثلاثة أربعة خمسة ستة سالم", "other.jpg", "jpg", true, 5001, 5001,
                    "2015-03-31T13:00:00Z");
            // A descendant category with none of the other example terms or fields.
            Document child = new Document();
            child.add(new StoredField("testId", "E"));
            child.add(new TextField(BasicProps.CATEGORY, "reports", Store.NO));
            writer.addDocument(child);
            writer.forceMerge(1);
            try (var reader = DirectoryReader.open(writer)) {
                var searcher = new IndexSearcher(reader);
                IIPEDSource source = (IIPEDSource) Proxy.newProxyInstance(IIPEDSource.class.getClassLoader(),
                        new Class<?>[] { IIPEDSource.class }, (proxy, method, params) -> switch (method.getName()) {
                        case "getAnalyzer" -> analyzer;
                        case "getReader" -> reader;
                        case "getLeafReader" -> reader.leaves().get(0).reader();
                        case "getDescendantsCategories" -> "documents".equals(params[0]) ? Set.of("reports") : Set.of();
                        default -> throw new UnsupportedOperationException(method.getName());
                        });
                QueryBuilder builder = new QueryBuilder(source);
                List<String> failures = new ArrayList<>();
                for (int i = 0; i < examples.getLength(); i++) {
                    Element code = (Element) ((Element) examples.item(i)).getElementsByTagName("code").item(0);
                    String id = code.getAttribute("id");
                    String query = code.getTextContent();
                    String matches = expected.remove(id);
                    assertNotNull("Missing or duplicate example: " + query, matches);
                    var parsed = builder.getQuery(query);
                    var actual = new TreeSet<String>();
                    for (var hit : searcher.search(parsed, reader.maxDoc()).scoreDocs) {
                        actual.add(reader.storedFields().document(hit.doc).get("testId"));
                    }
                    if (!matches.equals(String.join("", actual))) {
                        failures.add(id + " (" + query + ") expected " + matches + ", got " + actual);
                    }
                }
                assertEquals("Wrong results", List.of(), failures);
                assertEquals("Examples missing from help", Set.of(), expected.keySet());
            }
        }
    }

    private static void add(IndexWriter writer, String id, String text, String name, String ext, boolean deleted,
            long size, int width, String modified) throws IOException {
        Document doc = new Document();
        doc.add(new StoredField("testId", id));
        doc.add(new TextField(BasicProps.CONTENT, text, Store.NO));
        doc.add(new TextField(BasicProps.NAME, name, Store.NO));
        doc.add(new TextField(BasicProps.EXT, ext, Store.NO));
        doc.add(new StringField(BasicProps.DELETED, Boolean.toString(deleted), Store.NO));
        doc.add(new StringField(BasicProps.MODIFIED, modified, Store.NO));
        doc.add(new TextField(BasicProps.CATEGORY, "A".equals(id) ? "documents" : "other", Store.NO));
        doc.add(new TextField(ExtraProperties.MESSAGE_SUBJECT, "C".equals(id) ? "طلب شراء" : "طلب", Store.NO));
        doc.add(new LongPoint(BasicProps.LENGTH, size));
        doc.add(new IntPoint("image:Width", width));
        writer.addDocument(doc);
    }
}