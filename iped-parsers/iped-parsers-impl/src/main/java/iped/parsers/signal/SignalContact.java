package iped.parsers.signal;

import iped.parsers.chat.SignalPartyStringBuilder;

public class SignalContact {

    private static final String UNKNOWN = "Unknown";

    private final long id;
    private final String phone;
    private final String profileGivenName;
    private final String profileFamilyName;
    private final String profileJoinedName;
    private final String systemDisplayName;
    private final String groupId;
    // Signal account identifier and username. Since phone number privacy (2024) a contact
    // may have no phone number at all, and these are then the only stable identifiers.
    private String aci;
    private String pni;
    private String username;
    // RecipientTable.RecipientType: 0 individual, 1 MMS, 2 group v1, 3 group v2,
    // 4 story distribution list, 5 call link
    private int recipientType;
    // Name of the story distribution list, for a recipient of type 4
    private String distributionListName;
    private boolean blocked;
    private boolean hidden;
    private String about;
    private String note;
    // RecipientTable.RegisteredState: 0 unknown, 1 registered, 2 not registered
    private int registered;
    // Decrypted profile picture from app_avatars, or null
    private byte[] avatar;

    // Short tag of the database the contact is a row of, which qualifies its id
    private String database;

    public SignalContact(long id, String phone, String profileGivenName, String profileFamilyName,
            String profileJoinedName, String systemDisplayName, String groupId) {
        this.id = id;
        this.phone = phone;
        this.profileGivenName = profileGivenName;
        this.profileFamilyName = profileFamilyName;
        this.profileJoinedName = profileJoinedName;
        this.systemDisplayName = systemDisplayName;
        this.groupId = groupId;
    }

    public long getId() {
        return id;
    }

    public void setAci(String aci) {
        this.aci = aci;
    }

    public String getAci() {
        return aci;
    }

    public String getUsername() { return username; }

    public String getProfileName() {
        if (profileJoinedName != null && !profileJoinedName.isBlank())
            return profileJoinedName;
        String given = profileGivenName != null ? profileGivenName.strip() : "";
        String family = profileFamilyName != null ? profileFamilyName.strip() : "";
        String name = (given + " " + family).strip();
        return name.isEmpty() ? null : name;
    }

    /** The name the contact has in the phone's address book, or null. */
    public String getSystemName() {
        return systemDisplayName != null && !systemDisplayName.isBlank() ? systemDisplayName : null;
    }

    public int getRecipientType() { return recipientType; }
    public void setRecipientType(int recipientType) { this.recipientType = recipientType; }

    public boolean isDistributionList() { return recipientType == 4 || distributionListName != null; }

    public String getDistributionListName() { return distributionListName; }
    public void setDistributionListName(String distributionListName) { this.distributionListName = distributionListName; }

    public boolean isBlocked() { return blocked; }
    public void setBlocked(boolean blocked) { this.blocked = blocked; }

    public boolean isHidden() { return hidden; }
    public void setHidden(boolean hidden) { this.hidden = hidden; }

    public String getAbout() { return about; }
    public void setAbout(String about) { this.about = about; }

    public String getNote() { return note; }
    public void setNote(String note) { this.note = note; }

    public int getRegistered() { return registered; }
    public void setRegistered(int registered) { this.registered = registered; }

    public byte[] getAvatar() { return avatar; }
    public void setAvatar(byte[] avatar) { this.avatar = avatar; }

    /** Phone number identity, "PNI:" followed by a UUID in the recipient table. */
    public String getPni() {
        return pni;
    }

    public void setPni(String pni) {
        this.pni = pni;
    }

    /**
     * True when the recipient is a Signal account or a phone number: something outside this
     * database identifies it. Signal's release notes channel, for one, is a local recipient
     * with a name only.
     */
    public boolean hasAccountId() {
        return (phone != null && !phone.isBlank()) || (aci != null && !aci.isBlank())
                || (username != null && !username.isBlank());
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getPhone() {
        return phone;
    }

    public boolean isGroup() {
        return groupId != null && !groupId.isBlank();
    }

    /** A person: neither a group, a story distribution list nor a call link. */
    public boolean isIndividual() {
        return !isGroup() && !isDistributionList() && recipientType != 5;
    }

    public String getGroupId() {
        return groupId;
    }

    /** True when the recipient has any name or phone number of its own. */
    public boolean isIdentified() {
        return !getDisplayName().equals(UNKNOWN);
    }

    /** Best available display name for this contact. */
    public String getDisplayName() {
        if (systemDisplayName != null && !systemDisplayName.isBlank())
            return systemDisplayName;
        if (profileJoinedName != null && !profileJoinedName.isBlank())
            return profileJoinedName;
        if (profileGivenName != null && !profileGivenName.isBlank()) {
            String full = profileGivenName;
            if (profileFamilyName != null && !profileFamilyName.isBlank())
                full += " " + profileFamilyName;
            return full;
        }
        if (phone != null && !phone.isBlank())
            return phone;
        if (username != null && !username.isBlank())
            return username;
        return UNKNOWN;
    }

    /** The name of the contact, from the address book or its profile; null when it has none. */
    public String getName() {
        if (systemDisplayName != null && !systemDisplayName.isBlank())
            return systemDisplayName.strip();
        return getProfileName();
    }

    /**
     * Identifier of the contact in metadata and reports, as {@link SignalPartyStringBuilder}
     * writes it: the name, then the phone number and the username, or the account id
     * (ACI) when there are none, so that unrelated people sharing a name do not collapse
     * into a single node in link analysis.
     */
    public void setDatabase(String database) { this.database = database; }

    public String getFullId() {
        return new SignalPartyStringBuilder().withRecipientId(id).withDatabase(database).withName(getName())
                .withPhoneNumber(phone)
                .withUsername(username).withUserId(aci).build();
    }
}
