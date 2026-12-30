package iped.parsers.external;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeNotNull;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;

import javax.xml.parsers.ParserConfigurationException;
import javax.xml.transform.TransformerException;

import org.apache.commons.lang3.SystemUtils;
import org.apache.tika.exception.TikaException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.BodyContentHandler;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import iped.parsers.util.ExternalParserConfigGenerator;
import iped.parsers.util.TestTools;
import iped.parsers.util.ToXMLContentHandler;


public class ExternalParserTest implements ExternalParsersConfigReaderMetKeys {
    // the tools are unpacked by maven: see TestTools
    private static String tmpPath = TestTools.RELATIVE_DIR;
    private static String XMLFilePath = TestTools.ROOT + "/ExternalParsers.xml";
    private static File XMLFile;
    private static List<ExternalParser> parsers;
    private static ExternalParser superfetchParser, prefetchParser, recyclebinParser,
        recyclebinInfo2Parser, evtxLogParser, evtLogParser, metadataExtractionParser;

    private static ExternalParserConfigGenerator createExternalParserConfig(String name, String toolPath, String checkCmd, String cmd,
        String mimeType, int firstLinesToIgnore, String charset, String... matchPatterns) throws TikaException, TransformerException {

        ExternalParserConfigGenerator parserConfigGenerator = new ExternalParserConfigGenerator();
        parserConfigGenerator.setParserName(name);
        parserConfigGenerator.setWinToolPath(toolPath);
        parserConfigGenerator.setCheckCommand(checkCmd);
        parserConfigGenerator.setErrorCodes(1);
        parserConfigGenerator.setCommand(cmd);
        HashSet<MediaType> mimeTypes = new HashSet<>();
        mimeTypes.add(MediaType.application(mimeType));
        parserConfigGenerator.addMimeTypes(mimeTypes);
        parserConfigGenerator.setFirstLinesToIgnore(firstLinesToIgnore);
        parserConfigGenerator.setOutputCharset(charset);
        if (matchPatterns != null) parserConfigGenerator.addMatchPatterns(matchPatterns);

        return parserConfigGenerator;
    }


    @BeforeClass
    public static void setUp() throws IOException, TikaException, TransformerException, ParserConfigurationException, SAXException {
        XMLFile = new File(XMLFilePath);
        XMLFile.getParentFile().mkdirs();
        XMLFile.delete();

        if (SystemUtils.IS_OS_WINDOWS) {
            for (String tool : new String[] { "libagdb", "sccainfo", "rifiuti2", "evtxexport", "evtexport" }) {
                TestTools.dir(tool);
            }
        }

        // add SuperFetch parser configuration to xml file
        ExternalParserConfigGenerator superfetchConfigGenerator = createExternalParserConfig("SuperFetchParser", tmpPath + "libagdb/", 
            "agdbinfo -V", "agdbinfo ${INPUT}", "x-superfetch", 0, "ISO-8859-1");
        superfetchConfigGenerator.writeDocumentToFile(XMLFile);

        // append Prefetch parser configuration to the same file
        ExternalParserConfigGenerator prefetchConfigGenerator = createExternalParserConfig("PrefetchParser", tmpPath + "sccainfo/",
            "sccainfo -V", "sccainfo ${INPUT}", "x-prefetch", 0, "ISO-8859-1");
        prefetchConfigGenerator.setUnescapeOutput(true);
        prefetchConfigGenerator.writeDocumentToFile(XMLFile);

        // append RecycleBin parser
        ExternalParserConfigGenerator recyclebinConfigGenerator = createExternalParserConfig("RecycleBinParser", tmpPath + "rifiuti2/",
            "rifiuti-vista -v", "rifiuti-vista ${INPUT}", "x-recyclebin", 3, "UTF-8");
        recyclebinConfigGenerator.writeDocumentToFile(XMLFile);

        // append RecycleBinInfo2 parser
        ExternalParserConfigGenerator recyclebinInfo2ConfigGenerator = createExternalParserConfig("RecycleInfo2Parser", tmpPath + "rifiuti2/",
            "rifiuti2 -v", "rifiuti2 ${INPUT}", "x-info2", 3, "UTF-8");
        recyclebinInfo2ConfigGenerator.setWinToolName("rifiuti");
        recyclebinInfo2ConfigGenerator.writeDocumentToFile(XMLFile);

        // append EvtxLogParser parser
        ExternalParserConfigGenerator evtxLogConfigGenerator = createExternalParserConfig("EvtxLogParser", tmpPath + "evtxexport/",
            "evtxexport -V", "evtxexport ${INPUT}", "x-elf-file", 0, "ISO-8859-1");
        evtxLogConfigGenerator.writeDocumentToFile(XMLFile);

        // append EvtLogParser parser
        ExternalParserConfigGenerator evtLogConfigGenerator = createExternalParserConfig("EvtLogParser", tmpPath + "evtexport/",
            "evtexport -V", "evtexport ${INPUT}", "x-elf-log", 0, "ISO-8859-1");
        evtLogConfigGenerator.writeDocumentToFile(XMLFile);

        // append EvtxLogParser parser with metadata extraction
        String patt1 = "\\s*(\\w{3} \\d{2}, \\d{4} \\d{2}:\\d{2}:\\d{2}\\.\\d+ UTC).*";
        String patt2 = "\\s*(Event number\\s*:\\s*\\d{1,3}).*";
        ExternalParserConfigGenerator evtxMetaConfigGenerator = createExternalParserConfig("EvtxLogMetadataParser", tmpPath + "evtxexport/",
            "evtxexport -V", "evtxexport ${INPUT}", "x-elf-file", 0, "ISO-8859-1", patt1, patt2);
        evtxMetaConfigGenerator.writeDocumentToFile(XMLFile);

        parsers = ExternalParsersConfigReader.read(new FileInputStream(XMLFile));

        // assign parsers
        for (ExternalParser parser : parsers) {
            String parserName = parser.getParserName();
            if (parserName.equals("SuperFetchParser"))           superfetchParser = parser;
            else if (parserName.equals("PrefetchParser"))        prefetchParser = parser;
            else if (parserName.equals("RecycleBinParser"))      recyclebinParser = parser;
            else if (parserName.equals("RecycleInfo2Parser"))    recyclebinInfo2Parser = parser;
            else if (parserName.equals("EvtxLogParser"))         evtxLogParser = parser;
            else if (parserName.equals("EvtLogParser"))          evtLogParser = parser;
            else if (parserName.equals("EvtxLogMetadataParser")) metadataExtractionParser = parser;
        }

    }

    @AfterClass
    public static void tearDown() throws IOException {
        XMLFile.delete();
    }

    @Test
    public void testSuperFetch() throws IOException, TikaException, SAXException, TransformerException {

        ContentHandler handler = new BodyContentHandler(1 << 20);
        ParseContext context = new ParseContext();
        Metadata metadata = new Metadata();
        String fileName = "test_superfetchAgGlFgAppHistory.db";
        metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, fileName);

        try (TikaInputStream stream = TikaInputStream.get(this.getClass().getResourceAsStream("/test-files/" + fileName))) {
            assumeNotNull(superfetchParser);
            superfetchParser.parse(stream, handler, metadata, context);
            String hts = handler.toString();

            assertTrue(hts.contains("\\DEVICE\\HARDDISKVOLUME2"));
            assertTrue(hts.contains("Mar 25, 2015 11:08:36"));
            assertTrue(hts.contains("0xca0c7a4"));
            assertTrue(hts.contains("3573"));
            assertTrue(hts.contains("EXCEL.EXE"));
        }
    }

    @Test
    public void testPreFetch() throws IOException, TikaException, SAXException, TransformerException {

        ContentHandler handler = new BodyContentHandler(1 << 20);
        ParseContext context = new ParseContext();
        Metadata metadata = new Metadata();
        String fileName = "test_prefetch.pf";
        metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, fileName);

        try (TikaInputStream stream = TikaInputStream.get(this.getClass().getResourceAsStream("/test-files/" + fileName))) {
            assumeNotNull(prefetchParser);
            prefetchParser.parse(stream, handler, metadata, context);
            String hts = handler.toString();

            assertTrue(hts.contains("TEAMS.EXE"));
            assertTrue(hts.contains("30"));
            assertTrue(hts.contains("0x92d8a64c"));
            assertTrue(hts.contains("Jun 08, 2022 12:09:38.412736500 UTC"));
            assertTrue(hts.toLowerCase().contains("users\\felipe costa\\appdata\\local\\microsoft\\teams\\current\\teams.exe"));
        }
    }

    @Test
    public void testPreFetchPreviewKeepsLineBreaks() throws IOException, TikaException, SAXException, TransformerException {

        ToXMLContentHandler handler = new ToXMLContentHandler();
        ParseContext context = new ParseContext();
        Metadata metadata = new Metadata();
        String fileName = "test_prefetch.pf";
        metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, fileName);

        try (TikaInputStream stream = TikaInputStream.get(this.getClass().getResourceAsStream("/test-files/" + fileName))) {
            assumeNotNull(prefetchParser);
            prefetchParser.parse(stream, handler, metadata, context);
            String hts = handler.toString();

            int start = hts.indexOf("<pre>");
            int end = hts.indexOf("</pre>");
            assertTrue(start != -1);
            assertTrue(end > start);

            String body = hts.substring(start + "<pre>".length(), end);
            assertTrue(body.contains("TEAMS.EXE"));
            assertTrue(body.split("\n", -1).length > 5);
        }
    }

    @Test
    public void testRecycleBin() throws IOException, TikaException, SAXException, TransformerException {

        ContentHandler handler = new BodyContentHandler(1 << 20);
        ParseContext context = new ParseContext();
        Metadata metadata = new Metadata();
        String fileName = "test_recyclebin.png";
        metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, fileName);

        try (TikaInputStream stream = TikaInputStream.get(this.getClass().getResourceAsStream("/test-files/" + fileName))) {
            assumeNotNull(recyclebinParser);
            recyclebinParser.parse(stream, handler, metadata, context);
            String hts = handler.toString();

            assertTrue(hts.contains("2022-06-29 12:56:50"));
            assertTrue(hts.contains("473831"));
            assertTrue(hts.contains("C:\\Users\\Felipe Costa\\OneDrive\\Área de Trabalho\\test_lenaPng.png"));
        }
    }

    @Test
    public void testRecycleBinInfo2() throws IOException, TikaException, SAXException, TransformerException {

        ContentHandler handler = new BodyContentHandler(1 << 20);
        ParseContext context = new ParseContext();
        Metadata metadata = new Metadata();
        String fileName = "test_recyclebinINFO2";
        metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, fileName);

        try (TikaInputStream stream = TikaInputStream.get(this.getClass().getResourceAsStream("/test-files/" + fileName))) {
            assumeNotNull(recyclebinInfo2Parser);
            recyclebinInfo2Parser.parse(stream, handler, metadata, context);
            String hts = handler.toString();

            assertTrue(hts.contains("2008-10-28 15:53:42"));
            assertTrue(hts.contains("No") || hts.contains("FALSE"));
            assertTrue(hts.contains("4096"));
            assertTrue(hts.contains("C:\\Documents and Settings\\All Users\\Desktop\\有道桌面词典.lnk"));
            assertTrue(hts.contains("2008-11-19 05:07:35"));
            assertTrue(hts.contains("Yes") || hts.contains("TRUE"));
            assertTrue(hts.contains("2727936"));
            assertTrue(hts.contains("C:\\Documents and Settings\\Administrator\\Desktop\\GetDataBackforFAT-v3.63_PConline"));
        }
    }


    @Test
    public void testEvtxLogParser() throws IOException, TikaException, SAXException, TransformerException {

        ContentHandler handler = new BodyContentHandler(1 << 25);
        ParseContext context = new ParseContext();
        Metadata metadata = new Metadata();
        String fileName = "test_evtxLog.evtx";
        metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, fileName);

        try (TikaInputStream stream = TikaInputStream.get(this.getClass().getResourceAsStream("/test-files/" + fileName))) {
            assumeNotNull(evtxLogParser);
            evtxLogParser.parse(stream, handler, metadata, context);
            String hts = handler.toString();

            assertTrue(hts.contains("Jun 29, 2022 15:11:27.519191500 UTC"));
            assertTrue(hts.contains("Microsoft-Windows-Servicing"));
            assertTrue(hts.contains("Microsoft-Hyper-V-ClientEdition"));
            assertTrue(hts.contains("0x0"));
            assertTrue(hts.contains("DISM Package Manager Provider"));
            assertTrue(hts.contains("Jun 02, 2022"));
            assertTrue(hts.contains("Microsoft-Windows-Subsystem-Linux"));
            assertTrue(hts.contains("Microsoft-Windows-Lxss-Optional"));
            assertTrue(hts.contains("0d (13)"));
        }
    }

    @Test
    public void testMetadataExtraction() throws IOException, TikaException, SAXException, TransformerException {

        ContentHandler handler = new BodyContentHandler(1 << 25);
        ParseContext context = new ParseContext();
        Metadata metadata = new Metadata();
        String fileName = "test_evtxLog.evtx";
        metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, fileName);

        try (TikaInputStream stream = TikaInputStream.get(this.getClass().getResourceAsStream("/test-files/" + fileName))) {
            assumeNotNull(metadataExtractionParser);
            metadataExtractionParser.parse(stream, handler, metadata, context);
            List<String> writtenTimes = Arrays.asList(metadata.getValues("pattern_0"));
            List<String> eventNumbers = Arrays.asList(metadata.getValues("pattern_1"));

            assertTrue(writtenTimes.contains("Jun 29, 2022 15:11:27.519191500 UTC"));
            assertTrue(writtenTimes.contains("Apr 08, 2021 12:45:17.688286800 UTC"));
            assertTrue(writtenTimes.contains("Aug 12, 2021 14:30:57.746026700 UTC"));
            assertTrue(writtenTimes.contains("Jun 29, 2022 15:11:27.519191500 UTC"));

            for (int i = 1; i <= 604; i++) {
                assertTrue(eventNumbers.get(i-1).matches("Event number.*" + String.valueOf(i)));
            }

        }
    }

    @Test
    public void testToolNotFound() throws IOException, SAXException {

        ExternalParser parser = new ExternalParser();
        parser.setParserName("MissingToolParser");
        parser.setCommand("iped-missing-external-tool " + ExternalParser.INPUT_FILE_TOKEN);

        Metadata metadata = new Metadata();
        metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, "test_evtxLog.evtx");

        try (TikaInputStream stream = TikaInputStream.get(this.getClass().getResourceAsStream("/test-files/test_evtxLog.evtx"))) {
            parser.parse(stream, new BodyContentHandler(), metadata, new ParseContext());
            fail("A TikaException should be thrown if the external tool can not be started");
        } catch (TikaException e) {
            assertTrue(e.getCause() instanceof IOException);
        }
    }

    @Test(timeout = 60000)
    public void testInputSentToStdin() throws IOException, TikaException, SAXException {

        // sort only writes its output after reading the input until the end
        ExternalParser parser = new ExternalParser();
        parser.setParserName("SortParser");
        parser.setCommand("sort");

        ContentHandler handler = new BodyContentHandler();
        byte[] input = "banana\ncherry\napple\n".getBytes(StandardCharsets.UTF_8);

        try (TikaInputStream stream = TikaInputStream.get(input)) {
            parser.parse(stream, handler, new Metadata(), new ParseContext());
        }
        assertEquals(Arrays.asList("apple", "banana", "cherry"), handler.toString().trim().lines().toList());
    }

}
