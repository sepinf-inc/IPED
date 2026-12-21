package iped.engine.task.regex.validator.crypto;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import dk.brics.automaton.Automaton;
import dk.brics.automaton.AutomatonMatcher;
import dk.brics.automaton.DatatypesAutomatonProvider;
import dk.brics.automaton.RegExp;
import dk.brics.automaton.RunAutomaton;

public class NanoAddressValidatorServiceTest {

    // The genesis account, the burn address and a donation account; all three
    // pass checkAddress of the nanocurrency JavaScript library.
    private static final String GENESIS = "nano_3t6k35gi95xu6tergt6p69ck76ogmitsa8mnijtpxm9fkcm736xtoncuohr3";
    private static final String BURN = "nano_1111111111111111111111111111111111111111111111111111hifc8npp";
    private static final String LEGACY = "xrb_1ipx847tk8o46pwxt5qjdbncjqcbwcc1rrmqnkztrfjy5k7z4imsrata9est";

    NanoAddressValidatorService service = new NanoAddressValidatorService();

    @Test
    public void testMatchDefaultRegex() {
        RegExp regex = new RegExp("(nano|xrb)_[13][13-9a-km-uw-z]{59}");
        Automaton automaton = regex.toAutomaton(new DatatypesAutomatonProvider());
        RunAutomaton pattern = new RunAutomaton(automaton);
        AutomatonMatcher fullMatcher = pattern.newMatcher("pay to " + GENESIS + " today");
        assertTrue(fullMatcher.find());
        assertTrue(pattern.newMatcher(LEGACY).find());
    }

    @Test
    public void testValidNanoAddress() {
        assertTrue(service.validateNanoAddress(GENESIS));
        assertTrue(service.validateNanoAddress(BURN));
        assertTrue(service.validateNanoAddress(LEGACY));
        assertTrue(service.validateNanoAddress(GENESIS.replace("nano_", "xrb_")));
    }

    @Test
    public void testNotValidNanoAddress() {
        // checksum mutations
        assertFalse(service.validateNanoAddress(GENESIS.substring(0, 64) + "4"));
        assertFalse(service.validateNanoAddress(BURN.substring(0, 64) + "q"));
        // a key character changed, so the checksum no longer matches
        assertFalse(service.validateNanoAddress("nano_3t6k35gi95xu6tergt6p69ck76ogmitsa8mnijtpxm9fkcm736xtoncuohr3".replace("3t6k", "3t7k")));
        // wrong prefix, first character, alphabet, length
        assertFalse(service.validateNanoAddress(GENESIS.replace("nano_", "xno_")));
        assertFalse(service.validateNanoAddress(GENESIS.replace("nano_3", "nano_5")));
        assertFalse(service.validateNanoAddress(GENESIS.substring(0, 63) + "0v"));
        assertFalse(service.validateNanoAddress(GENESIS.substring(0, 64)));
        assertFalse(service.validateNanoAddress(GENESIS + "3"));
        assertFalse(service.validateNanoAddress(""));
        assertFalse(service.validateNanoAddress(null));
    }

}
