package iped.parsers.chat;

import junit.framework.TestCase;

public class SignalPartyStringBuilderTest extends TestCase {

    private static final String ACI = "aaaaaaaa-1111-2222-3333-bbbbbbbbbbbb";

    public void testNameAndPhone() {
        assertEquals("Alice (+5511999990001)",
                new SignalPartyStringBuilder().withName("Alice").withPhoneNumber("+5511999990001").withUserId(ACI).build());
    }

    public void testPhoneAndUsername() {
        assertEquals("Alice (+5511999990001 | @alice.01)", new SignalPartyStringBuilder().withName("Alice")
                .withPhoneNumber("5511999990001").withUsername("alice.01").build());
    }

    public void testAccountIdWhenNothingElseIdentifies() {
        assertEquals("Alice (ID:" + ACI + ")", new SignalPartyStringBuilder().withName("Alice").withUserId(ACI).build());
        assertEquals("[ID:" + ACI + "]", new SignalPartyStringBuilder().withUserId(ACI).build());
    }

    public void testRecipientIdKeepsUnidentifiedPeopleApart() {
        assertEquals("Ana (rid:7)", new SignalPartyStringBuilder().withRecipientId(7).withName("Ana").build());
        // Ids repeat across databases: qualified, two devices keep their people apart
        assertEquals("[rid:7@1a2b3c4d]",
                new SignalPartyStringBuilder().withRecipientId(7).withDatabase("1a2b3c4d").build());
    }

    public void testPhoneNumberAsIdentifier() {
        // As some extractions identify the party of a Signal chat
        assertEquals("Bob (+5511999990002)",
                new SignalPartyStringBuilder().withName("Bob").withUserId("+5511999990002").build());
    }

    public void testFactory() {
        assertTrue(PartyStringBuilderFactory.getBuilder("Signal") instanceof SignalPartyStringBuilder);
    }
}
