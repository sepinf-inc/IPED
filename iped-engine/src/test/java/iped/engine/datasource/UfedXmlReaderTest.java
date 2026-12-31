package iped.engine.datasource;

import static org.junit.Assert.assertEquals;

import java.io.File;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;

import org.apache.tika.metadata.Metadata;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import iped.content.TikaManager;
import iped.data.IItem;
import iped.engine.config.ConfigurationManager;
import iped.engine.config.ParsingTaskConfig;
import iped.engine.config.ProcessingPriorityConfig;
import iped.engine.core.Manager;
import iped.engine.core.ProcessingQueues;
import iped.engine.data.CaseData;
import iped.properties.ExtraProperties;
import iped.utils.UTF8Properties;
import sun.reflect.ReflectionFactory;

public class UfedXmlReaderTest {

    // a phone that used the number 111 and then 222
    private static final String REPORT = "<project id=\"1\" xmlns=\"http://pa.cellebrite.com/report/2.0\">"
            + "<metadata section=\"Device Info\">"
            + "<item name=\"MSISDN\" group=\"Last known use: %s\">111</item>"
            + "<item name=\"MSISDN\" group=\"Last known use: 25/12/2021 11:00:00 +00:00\">222</item>"
            + "</metadata><decodedData><modelType type=\"Call\">%s</modelType></decodedData></project>";

    private static final String CALL = "<model type=\"Call\" id=\"%s\">"
            + "<field name=\"Type\"><value type=\"CallType\">Incoming</value></field>"
            + "<field name=\"TimeStamp\"><value type=\"TimeStamp\">%1$s</value></field></model>";

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private CaseData caseData = new CaseData();
    private ProcessingQueues queues;

    @Before
    public void setUp() throws Exception {
        TikaManager.initializeTikaConfig(false, false);
        UTF8Properties properties = new UTF8Properties();
        properties.setProperty(ParsingTaskConfig.NUM_EXTERNAL_PARSERS, "2");
        properties.setProperty("phoneParsersToUse", "all");
        ParsingTaskConfig parsingConfig = new ParsingTaskConfig();
        parsingConfig.processProperties(properties);
        ConfigurationManager config = ConfigurationManager.createInstance(null);
        config.addObject(parsingConfig);
        config.addObject(new ProcessingPriorityConfig());

        // the reader sends the items to the queue of the Manager
        queues = new ProcessingQueues(caseData);
        Manager manager = (Manager) ReflectionFactory.getReflectionFactory()
                .newConstructorForSerialization(Manager.class, Object.class.getDeclaredConstructor()).newInstance();
        setField(Manager.class, "processingQueues", manager, queues);
        setField(Manager.class, "instance", null, manager);
    }

    @After
    public void tearDown() throws Exception {
        setField(Manager.class, "instance", null, null);
        setField(ConfigurationManager.class, "singleton", null, null);
    }

    private static void setField(Class<?> clazz, String name, Object object, Object value) throws Exception {
        Field field = clazz.getDeclaredField(name);
        field.setAccessible(true);
        field.set(object, value);
    }

    /** Returns the own number set in each incoming call, by the date of the call. */
    private Map<String, String> readCalls(String lastUse, String... dates) throws Exception {
        StringBuilder calls = new StringBuilder();
        for (String date : dates) {
            calls.append(String.format(CALL, date));
        }
        File root = tmp.newFolder();
        Files.writeString(new File(root, "report.xml").toPath(), String.format(REPORT, lastUse, calls));
        try (UfedXmlReader reader = new UfedXmlReader(caseData, tmp.getRoot(), false) {
            @Override
            public String getEvidenceName(File datasource) {
                return datasource.getName();
            }
        }) {
            reader.read(root);
        }

        Map<String, String> numbers = new HashMap<>();
        IItem item;
        while ((item = queues.pollFromCurrentQueue()) != null) {
            Metadata metadata = item.getMetadata();
            String to = metadata.get(ExtraProperties.COMMUNICATION_TO);
            if (to != null) {
                numbers.put(metadata.get(ExtraProperties.COMMUNICATION_DATE), to.split(" ")[0]);
            }
        }
        return numbers;
    }

    @Test
    public void testOwnNumberIsChosenByCallDate() throws Exception {
        Map<String, String> numbers = readCalls("19/10/2021 18:08:14 +00:00", "2021-10-19T09:00:00.000+00:00",
                "2021-11-20T10:00:00.000+00:00", "");
        assertEquals(3, numbers.size());
        assertEquals("111", numbers.get("2021-10-19T09:00:00Z"));
        assertEquals("222", numbers.get("2021-11-20T10:00:00Z"));
        // without a date, the last number used
        assertEquals("222", numbers.get(null));
    }

    @Test
    public void testLastKnownUseBetweenNoonAndOne() throws Exception {
        String month = String.format("%tb", LocalDate.of(2021, 10, 19));
        for (String day : new String[] { "19/10/2021", "19-" + month + "-21" }) {
            Map<String, String> numbers = readCalls(day + " 12:08:14 +00:00", "2021-10-19T09:00:00.000+00:00");
            assertEquals(day, "111", numbers.get("2021-10-19T09:00:00Z"));
        }
    }
}
