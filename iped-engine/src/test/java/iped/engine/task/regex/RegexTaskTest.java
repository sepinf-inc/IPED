package iped.engine.task.regex;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import iped.engine.config.Configuration;
import iped.engine.config.ConfigurationManager;
import iped.engine.config.ExportByKeywordsConfig;
import iped.engine.config.RegexTaskConfig;
import iped.engine.data.Item;
import iped.engine.task.AbstractTask;

public class RegexTaskTest {

    private static final Path SHIPPED_CONFIG = Paths.get("../iped-app/resources/config/conf/RegexConfig.txt");

    private static final String[] SEPARATORS = { " ", ",", ";", "\t", "\n", "\r\n", ", ", "  " };

    // Fictitious numbers, with valid check digits
    private static final String[] CPFS = { "900000001-75", "90000000680", "900.000.011-47", "900000002-56",
            "90000000760", "900.000.012-28", "900.000.013-09" };

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private final Map<Field, Object> savedState = new LinkedHashMap<>();

    @Before
    public void setUp() throws Exception {
        // Preserve the process-wide state used by other task tests.
        for (String name : new String[] { "regexList", "regexFull", "regexValidator" }) {
            saveAndClear(RegexTask.class, name);
        }
        saveAndClear(ConfigurationManager.class, "singleton");
    }

    @After
    public void tearDown() throws Exception {
        for (Map.Entry<Field, Object> entry : savedState.entrySet()) {
            entry.getKey().set(null, entry.getValue());
        }
    }

    @Test
    public void testAllItemsOfListAreFound() throws Exception {
        RegexTask task = createTaskFromShippedConfig("BR_CPF");
        for (String separator : SEPARATORS) {
            assertListIsFound(task, "BR_CPF", separator, CPFS);
        }
    }

    @Test
    public void testAllItemsOfOtherListsAreFound() throws Exception {
        RegexTask task = createTaskFromShippedConfig("CREDIT_CARD", "MAC_ADDRESS", "CRYPTOCOIN_BITCOIN_ADDRESS",
                "EMAIL");
        for (String separator : SEPARATORS) {
            assertListIsFound(task, "CREDIT_CARD", separator, "4111 1111 1111 1111", "5555 5555 5555 4444",
                    "4012 8888 8888 1881");
            assertListIsFound(task, "MAC_ADDRESS", separator, "00:1a:2b:3c:4d:5e", "00:1a:2b:3c:4d:5f",
                    "00:1a:2b:3c:4d:60");
            assertListIsFound(task, "CRYPTOCOIN_BITCOIN_ADDRESS", separator, "1A1zP1eP5QGefi2DMPTfTL5SLmv7DivfNa",
                    "1BvBMSEYstWetqTFn5Au4m4GFg7xJaNVN2", "3J98t1WpEZ73CNmQviecrnyiWrnqRhWNLy");
            assertListIsFound(task, "EMAIL", separator, "a1@example.com", "b2@example.com", "c3@example.com");
        }
    }

    @Test
    public void testDifferentRegexesWithSingleSeparator() throws Exception {
        RegexTask task = createTaskFromShippedConfig("BR_CPF", "BR_CNPJ", "CREDIT_CARD", "EMAIL");
        String text = "\n900.000.011-47,11.222.333/0001-81,4111 1111 1111 1111,a1@example.com,900000001-75\n";
        Map<String, List<Long>> cpfs = new TreeMap<>();
        cpfs.put("900.000.011-47", Arrays.asList(1L));
        cpfs.put("900000001-75", Arrays.asList((long) text.indexOf("900000001-75")));
        Item item = process(task, text);
        assertEquals(cpfs, getHits(item, "BR_CPF"));
        assertEquals("[11.222.333/0001-81]", getHits(item, "BR_CNPJ").keySet().toString());
        assertEquals("[4111 1111 1111 1111]", getHits(item, "CREDIT_CARD").keySet().toString());
        assertEquals("[a1@example.com]", getHits(item, "EMAIL").keySet().toString());
    }

    @Test
    public void testItemRepeatedInListHasAllOffsets() throws Exception {
        RegexTask task = createTaskFromShippedConfig("BR_CPF");
        Map<String, List<Long>> expected = new TreeMap<>();
        expected.put("90000000680", Arrays.asList(1L, 13L, 25L));
        assertEquals(expected, getHits(process(task, " 90000000680 90000000680 90000000680 "), "BR_CPF"));
    }

    @Test
    public void testInvalidItemsDoNotHideTheNextOnes() throws Exception {
        RegexTask task = createTaskFromShippedConfig("BR_CPF");
        // Wrong check digit, too many digits and glued to a letter
        String text = " 90000000681 90000000680 900000006800 90000000760 x90000000841 90000000922 ";
        assertEquals("[90000000680, 90000000760, 90000000922]",
                getHits(process(task, text), "BR_CPF").keySet().toString());
    }

    @Test
    public void testItemsNextToPhonesAreFound() throws Exception {
        RegexTask task = createTaskFromShippedConfig("PHONE", "BR_CPF");
        for (String separator : SEPARATORS) {
            String text = "\n(61) 99999-9999" + separator + "90000000680" + separator + "(61) 99888-7777\n";
            Item item = process(task, text);
            assertEquals("[90000000680]", getHits(item, "BR_CPF").keySet().toString());
            // The characters around the number may be part of the phone hit
            assertEquals("[(61) 99888-7777, (61) 99999-9999]", getHits(item, "PHONE").keySet().stream()
                    .map(hit -> hit.replaceAll("[,;]", "").trim()).sorted().toList().toString());
        }
    }

    @Test
    public void testItemsSeparatedByNonAsciiLetterAreFound() throws Exception {
        // \b only handles ASCII letters and digits as part of a word
        RegexTask task = createTaskFromShippedConfig("PHONE", "BR_CPF");
        for (String separator : new String[] { "\u00e9", "\u4e2d", "\u0661" }) {
            String cpfs = " 90000000680" + separator + "90000000760 ";
            assertEquals("[90000000680, 90000000760]", getHits(process(task, cpfs), "BR_CPF").keySet().toString());
            Item item = process(task, "(61) 99999-9999" + separator + "90000000680 ");
            assertEquals("[90000000680]", getHits(item, "BR_CPF").keySet().toString());
            assertEquals(1, getHits(item, "PHONE").size());
        }
    }

    @Test
    public void testPhoneAlsoMatchedByOtherRegexIsFound() throws Exception {
        // Without the formatting characters, it has the same number of digits of a CPF
        RegexTask task = createTaskFromShippedConfig("PHONE", "BR_CPF");
        assertEquals("[ 61999999999,]", getHits(process(task, " 61999999999, "), "PHONE").keySet().toString());
    }

    @Test
    public void testPhonesAtTheEndOfTheTextOrOfTheNameAreFound() throws Exception {
        RegexTask task = createTaskFromShippedConfig("PHONE");
        String phone = "(61) 99999-9999";
        assertEquals("[" + phone + "]", getHits(process(task, phone), "PHONE").keySet().toString());
        assertEquals("[" + phone + "]", getHits(process(task, phone, ""), "PHONE").keySet().toString());
        assertEquals("[" + phone + "]", getHits(process(task, phone + "05/12/2026"), "PHONE").keySet().toString());
    }

    @Test
    public void testPhoneAtTheEndOfTheBufferIsFound() throws Exception {
        RegexTask task = createTaskFromShippedConfig("PHONE");
        String phone = "(61) 99999-9999";
        int start = (1 << 20) - phone.length();
        Map<String, List<Long>> expected = new TreeMap<>();
        expected.put(phone, Arrays.asList((long) start));
        assertEquals(expected, getHits(process(task, "|".repeat(start) + phone + "\nabc"), "PHONE"));
    }

    @Test
    public void testLongerMatchAfterSharedSeparatorIsPreferred() throws Exception {
        RegexTask task = createTaskFromShippedConfig("BR_CPF", "BR_CAR_PLATE", "IP_V4", "EMAIL", "URL");
        // They begin like a car plate or a CPF, valid or not
        for (String email : new String[] { "abc1234@example.com", "abc1234.silva@example.com",
                "90000000760@example.com", "00000000000@example.com" }) {
            for (String previous : new String[] { "90000000680", "10.0.0.1" }) {
                Item item = process(task, " " + previous + "," + email + ",90000000841 ");
                assertEquals("[" + email + "]", getHits(item, "EMAIL").keySet().toString());
                assertTrue(getHits(item, "BR_CPF").containsKey("90000000841"));
                assertTrue(getHits(item, "BR_CAR_PLATE").isEmpty());
            }
        }
        Item item = process(task, " 90000000680 www1234.com ");
        assertEquals("[www1234.com]", getHits(item, "URL").keySet().toString());
        assertTrue(getHits(item, "BR_CAR_PLATE").isEmpty());
    }

    @Test
    public void testRepeatedPhoneIsASingleHit() throws Exception {
        RegexTask task = createTaskFromShippedConfig("PHONE");
        String phone = "(61) 99999-9999 ";
        Map<String, List<Long>> expected = new TreeMap<>();
        expected.put(phone, Arrays.asList(0L, 16L, 32L));
        assertEquals(expected, getHits(process(task, phone.repeat(3)), "PHONE"));
    }

    @Test
    public void testSharedSeparatorIsKeptIfARegexNeedsIt() throws Exception {
        // Both match the second number, but only one of them without the separator
        RegexTask task = createTask("BR_CPF = \\b[0-9]{11}\\b\nTEST = [0-9]{11} ");
        Item item = process(task, " 90000000680 90000000760 ");
        assertEquals("[90000000680, 90000000760]", getHits(item, "BR_CPF").keySet().toString());
    }

    @Test
    public void testFieldsAfterUrlsAreFound() throws Exception {
        RegexTask task = createTaskFromShippedConfig("BR_CPF", "BR_CAR_PLATE", "EMAIL", "URL", "MONEY");
        for (String separator : new String[] { ",", ";", "|" }) {
            String text = " " + String.join(separator, "90000000680", "90000000760", "www1234.com", "90000000841",
                    "www5678.com", "a1@example.com") + " ";
            Item item = process(task, text);
            assertEquals("[90000000680, 90000000760, 90000000841]", getHits(item, "BR_CPF").keySet().toString());
            assertEquals("[a1@example.com]", getHits(item, "EMAIL").keySet().toString());
            // The separators may also be part of the first URL
            Map<String, List<Long>> urls = new TreeMap<>();
            int start = text.indexOf("www1234.com");
            urls.put(text.substring(start).trim(), Arrays.asList((long) start));
            urls.put("www5678.com" + separator, Arrays.asList((long) text.indexOf("www5678.com")));
            assertEquals(urls, getHits(item, "URL"));
            assertTrue(getHits(item, "BR_CAR_PLATE").isEmpty());
        }
        // The comma is not a separator here
        Item item = process(task, " 90000000680;www1234.com;3,813.74;90000000841 ");
        assertEquals("[3,813.74]", getHits(item, "MONEY").keySet().toString());
    }

    @Test
    public void testLongListWithUrlsDoesNotTakeQuadraticMemory() throws Exception {
        RegexTask task = createTaskFromShippedConfig("BR_CPF", "BR_CAR_PLATE", "URL");
        for (String fields : new String[] { "90000000680,www1234.com,", "90000000680;www1234.com,",
                "90000000680|www1234.com;90000000680,www1234.com|" }) {
            String text = " " + fields.repeat(5000);
            Item item = process(task, text);
            assertEquals(text.split("90000000680").length - 1, getHits(item, "BR_CPF").get("90000000680").size());
            int total = getHits(item, "URL").entrySet().stream()
                    .mapToInt(hit -> hit.getKey().length() * hit.getValue().size()).sum();
            assertTrue(total < 3 * text.length());
        }
    }

    @Test
    public void testMatchAfterSharedSeparatorIsUsedIfTheOtherIsNotValid() throws Exception {
        RegexTask task = createTask("BR_CPF = \\b[0-9]{11}\\b\nTEST = [0-9]{8}");
        // The second number is not a valid CPF, but the other regex matches its beginning
        Item item = process(task, " 90000000680 90000000761 ");
        assertEquals("[90000000680]", getHits(item, "BR_CPF").keySet().toString());
        assertEquals("[90000000]", getHits(item, "TEST").keySet().toString());
    }

    @Test
    public void testCpfAtInputBoundaries() throws Exception {
        RegexTask task = createTaskFromShippedConfig("BR_CPF");
        String cpf = "900.000.011-47";
        for (String text : List.of(cpf, cpf + " confirmado", "CPF: " + cpf, " " + cpf + " ")) {
            assertEquals(text, Map.of(cpf, List.of((long) text.indexOf(cpf))), getHits(process(task, text), "BR_CPF"));
        }
        assertTrue(getHits(process(task, "a" + cpf + " "), "BR_CPF").isEmpty());
        assertTrue(getHits(process(task, " " + cpf + "0"), "BR_CPF").isEmpty());
    }

    @Test
    public void testCpfAsItemName() throws Exception {
        RegexTask task = createTaskFromShippedConfig("BR_CPF");
        String cpf = "900.000.011-47";
        assertEquals(Map.of(cpf, List.of(0L)), getHits(process(task, cpf, ""), "BR_CPF"));
    }

    @Test
    public void testIsolatedIdentifiers() throws Exception {
        RegexTask task = createTaskFromShippedConfig("IP_V4", "CREDIT_CARD", "BR_CNPJ");
        assertIsolatedHit(task, "IP_V4", "10.0.0.1");
        assertIsolatedHit(task, "CREDIT_CARD", "4111 1111 1111 1111");
        assertIsolatedHit(task, "BR_CNPJ", "11.222.333/0001-81");
    }

    private void assertIsolatedHit(RegexTask task, String name, String value) throws Exception {
        assertEquals(Map.of(value, List.of(0L)), getHits(process(task, value), name));
    }

    @Test
    public void testCpfAcrossReadBoundary() throws Exception {
        RegexTask task = createTaskFromShippedConfig("BR_CPF");
        String cpf = "900.000.011-47";
        int size = 1 << 20;
        String text = "|".repeat(size - 7) + cpf + " " + cpf + " ";
        assertEquals(Map.of(cpf, List.of(size - 7L, size + 8L)), getHits(process(task, text), "BR_CPF"));
        // A block boundary is not a word boundary.
        assertTrue(getHits(process(task, "|".repeat(size - cpf.length()) + cpf + "0 "), "BR_CPF").isEmpty());
        assertTrue(getHits(process(task, "|".repeat(size - 1) + "0" + cpf + " "), "BR_CPF").isEmpty());
    }

    @Test
    public void testOnlyWordBoundariesCanMatchMissingCharacters() throws Exception {
        RegexTask task = createTask("WORD = \\babc\\b\nRAW = abc\nPREFIX, false, 1, 0 = .abc\nSUFFIX, false, 0, 1 = abc.");
        Item item = process(task, "abc");
        assertEquals(Map.of("abc", List.of(0L)), getHits(item, "RAW"));
        assertTrue(getHits(item, "PREFIX").isEmpty());
        assertTrue(getHits(item, "SUFFIX").isEmpty());
        assertEquals(Map.of("abc", List.of(0L)), getHits(item, "WORD"));
    }

    @Test
    public void testCompleteEmailBeforePlateOrCpfCanConsumeItsLocalPart() throws Exception {
        RegexTask task = createTaskFromShippedConfig("EMAIL", "BR_CAR_PLATE", "BR_CPF", "URL");
        for (String email : List.of("abc1234.silva@example.com", "abc1234@example.com", "00000000000@example.com",
                "90000000680@example.com")) {
            Item item = process(task, "Contato: " + email + " ");
            assertEquals(Map.of(email, List.of(9L)), getHits(item, "EMAIL"));
            assertTrue(getHits(item, "BR_CAR_PLATE").isEmpty());
            assertTrue(getHits(item, "BR_CPF").isEmpty());
            assertEquals(Map.of(email, List.of(0L)), getHits(process(task, email), "EMAIL"));
        }
        assertEquals(Map.of("abc1234", List.of(1L)), getHits(process(task, " abc1234 "), "BR_CAR_PLATE"));
        // A longer URL may include the next field. Only extend the new preference to email.
        Item csv = process(task, " www1234.com,90000000680 ");
        assertEquals(Map.of("90000000680", List.of(13L)), getHits(csv, "BR_CPF"));
    }

    @Test
    public void testCompetingEmailAcrossReadBoundary() throws Exception {
        RegexTask task = createTaskFromShippedConfig("EMAIL", "BR_CAR_PLATE");
        String email = "abc1234.silva@example.com";
        int offset = (1 << 20) - 11;
        Item item = process(task, "|".repeat(offset) + email + " ");
        assertEquals(Map.of(email, List.of((long) offset)), getHits(item, "EMAIL"));
        assertTrue(getHits(item, "BR_CAR_PLATE").isEmpty());
    }

    @Test
    public void testExplicitPrefixAndSuffix() throws Exception {
        RegexTask task = createTask("TEST, false, 1, 2 = [ ][0-9],[ ]");
        // The space is in the suffix of an item and is the prefix of the next one
        Map<String, List<Long>> expected = new TreeMap<>();
        expected.put("1", Arrays.asList(1L));
        expected.put("2", Arrays.asList(4L));
        expected.put("3", Arrays.asList(7L));
        assertEquals(expected, getHits(process(task, " 1, 2, 3, "), "TEST"));
    }

    @Test
    public void testRegexWithoutSuffixDoesNotOverlap() throws Exception {
        RegexTask task = createTask("TEST, false = [0-9]{3}");
        Map<String, List<Long>> expected = new TreeMap<>();
        expected.put("123", Arrays.asList(0L, 6L));
        expected.put("456", Arrays.asList(3L));
        assertEquals(expected, getHits(process(task, "12345612378"), "TEST"));
    }

    @Test(timeout = 60000)
    public void testMatchWithOnlySuffixDoesNotLoopForever() throws Exception {
        RegexTask task = createTask("TEST, false = a*\\b");
        Map<String, List<Long>> expected = new TreeMap<>();
        expected.put("", Arrays.asList(3L));
        expected.put("aa", Arrays.asList(0L));
        assertEquals(expected, getHits(process(task, "aa  "), "TEST"));
    }

    private void assertListIsFound(RegexTask task, String regexName, String separator, String... values)
            throws Exception {
        StringBuilder text = new StringBuilder("\n");
        Map<String, List<Long>> expected = new TreeMap<>();
        for (String value : values) {
            expected.put(value, Arrays.asList((long) text.length()));
            text.append(value).append(separator);
        }
        assertEquals("Separator '" + separator + "'", expected, getHits(process(task, text.toString()), regexName));
    }

    private RegexTask createTaskFromShippedConfig(String... regexNames) throws Exception {
        RegexTaskConfig config = new RegexTaskConfig();
        config.processTaskConfig(SHIPPED_CONFIG);
        // Building the automaton of all regexes would take too long
        config.getRegexList().removeIf(entry -> !Arrays.asList(regexNames).contains(entry.getRegexName()));
        assertEquals(regexNames.length, config.getRegexList().size());
        return createTask(config);
    }

    private RegexTask createTask(String regexLine) throws Exception {
        File file = temporaryFolder.newFile();
        Files.write(file.toPath(), regexLine.getBytes(StandardCharsets.UTF_8));
        RegexTaskConfig config = new RegexTaskConfig();
        config.processTaskConfig(file.toPath());
        return createTask(config);
    }

    private RegexTask createTask(RegexTaskConfig config) throws Exception {
        File enabled = temporaryFolder.newFile(Configuration.CONFIG_FILE);
        Files.write(enabled.toPath(), "enableRegexSearch = true".getBytes(StandardCharsets.UTF_8));
        config.processConfig(enabled.toPath());
        ConfigurationManager manager = ConfigurationManager.createInstance(null);
        manager.addObject(config);
        manager.addObject(new ExportByKeywordsConfig());
        RegexTask task = new RegexTask(new File(temporaryFolder.newFolder(), "regexAutomata.cache"));
        Field output = AbstractTask.class.getDeclaredField("output");
        output.setAccessible(true);
        output.set(task, temporaryFolder.getRoot());
        task.init(manager);
        return task;
    }

    private Item process(RegexTask task, String text) throws Exception {
        return process(task, "sample", text);
    }

    private Item process(RegexTask task, String name, String text) throws Exception {
        Item item = new Item();
        item.setName(name);
        item.setParsedTextCache(text);
        try {
            task.process(item);
        } finally {
            item.getTextCache().close();
        }
        return item;
    }

    @SuppressWarnings("unchecked")
    private Map<String, List<Long>> getHits(Item item, String regexName) {
        Map<String, List<Long>> result = new TreeMap<>();
        Collection<RegexHits> hits = (Collection<RegexHits>) item.getExtraAttribute(RegexTask.REGEX_PREFIX + regexName);
        if (hits != null) {
            for (RegexHits hit : hits) {
                List<Long> offsets = Arrays.stream(hit.getOffsets()).boxed().toList();
                result.put(hit.getHit(), offsets);
            }
        }
        return result;
    }

    private void saveAndClear(Class<?> type, String name) throws Exception {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        savedState.put(field, field.get(null));
        field.set(null, null);
    }

}
