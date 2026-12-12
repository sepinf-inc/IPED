package iped.engine.config;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertEquals;

import java.io.IOException;
import java.nio.file.Paths;
import java.nio.file.Path;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectOutputStream;
import java.io.ObjectInputStream;
import java.nio.file.Files;

import org.junit.Test;

import dk.brics.automaton.DatatypesAutomatonProvider;
import dk.brics.automaton.RegExp;
import dk.brics.automaton.RunAutomaton;
import iped.engine.config.RegexTaskConfig.RegexEntry;

public class RegexTaskConfigTest {

    // same compilation path used by RegexTask
    private static RunAutomaton compile(String regex) {
        return toRunAutomaton(RegexTaskConfig.replace(regex));
    }

    private static RunAutomaton toRunAutomaton(String replacedRegex) {
        return new RunAutomaton(new RegExp(replacedRegex).toAutomaton(new DatatypesAutomatonProvider()));
    }

    private static RunAutomaton compileFromShippedConfig(String regexName) throws IOException {
        RegexTaskConfig config = new RegexTaskConfig();
        config.processTaskConfig(Paths.get("../iped-app/resources/config/conf/RegexConfig.txt"));
        for (RegexEntry entry : config.getRegexList()) {
            if (entry.getRegexName().equals(regexName)) {
                return toRunAutomaton(entry.getRegex());
            }
        }
        throw new IllegalArgumentException(regexName);
    }

    // parses a config file with the given content, like a customized
    // RegexConfig.txt
    private static RegexTaskConfig parseConfig(String content) throws IOException {
        Path file = Files.createTempFile("RegexConfig", ".txt");
        try {
            Files.writeString(file, content);
            RegexTaskConfig config = new RegexTaskConfig();
            config.processTaskConfig(file);
            return config;
        } finally {
            Files.delete(file);
        }
    }

    @Test
    public void testNonWhitespaceClassDoesNotAbsorbRestOfRegex() {
        RunAutomaton pattern = compile("foo\\S\\d");
        assertTrue(pattern.run("fooX1"));
        assertFalse(pattern.run("foo 1"));
        assertFalse(pattern.run("fooX"));
    }

    @Test
    public void testPredefinedCharacterClasses() {
        assertTrue(compile("a\\sb").run("a b"));
        assertFalse(compile("a\\sb").run("axb"));

        assertTrue(compile("a\\Sb").run("axb"));
        assertFalse(compile("a\\Sb").run("a\tb"));

        assertTrue(compile("a\\db").run("a1b"));
        assertFalse(compile("a\\db").run("axb"));

        assertTrue(compile("a\\Db").run("axb"));
        assertFalse(compile("a\\Db").run("a1b"));

        assertTrue(compile("a\\wb").run("a_b"));
        assertFalse(compile("a\\wb").run("a-b"));

        assertTrue(compile("a\\Wb").run("a-b"));
        assertFalse(compile("a\\Wb").run("a_b"));
    }

    @Test
    public void testBrCarPlateMatchesOldAndMercosurPatterns() throws IOException {
        RunAutomaton pattern = compileFromShippedConfig("BR_CAR_PLATE");
        assertTrue(pattern.run(" ABC-1234 "));
        assertTrue(pattern.run(" ABC1234 "));
        assertTrue(pattern.run(" Placa ABC 1234 "));
        assertTrue(pattern.run(" ABC1D23 "));
        assertTrue(pattern.run(" ABC-1D23 "));
        assertTrue(pattern.run(" Placa ABC 1D23 "));
        assertFalse(pattern.run(" ABCD123 "));
        assertFalse(pattern.run(" AB11D23 "));
        assertFalse(pattern.run(" ABC1DD3 "));
        assertFalse(pattern.run(" ABC1D234 "));
    }

    @Test
    public void testConvertMatchesToLowerCaseDisabled() throws IOException {
        RegexTaskConfig config = parseConfig("convertMatchesToLowerCase = false\nTEST = abc\n");
        assertFalse(config.isConvertMatchesToLowerCase());
    }

    @Test
    public void testConvertMatchesToLowerCaseDefaultsToTrue() throws IOException {
        // a customized RegexConfig.txt without the new option must keep the old
        // behavior
        RegexTaskConfig config = parseConfig("TEST = abc\n");
        assertTrue(config.isConvertMatchesToLowerCase());
    }

    @Test
    public void testConvertMatchesToLowerCaseSurvivesSerialization() throws Exception {
        RegexTaskConfig config = parseConfig("formatRegexMatches = true\nconvertMatchesToLowerCase = false\nTEST = abc\n");

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(config);
        }
        RegexTaskConfig copy;
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            copy = (RegexTaskConfig) in.readObject();
        }

        assertTrue(copy.isFormatRegexMatches());
        assertFalse(copy.isConvertMatchesToLowerCase());
        assertEquals("TEST", copy.getRegexList().get(0).getRegexName());
    }

}
