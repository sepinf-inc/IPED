package iped.parsers.whatsapp;

import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.commons.lang3.StringUtils;

public class WAContact {

    // e.g. 5561999999999@s.whatsapp.net, 120363000000000000@g.us, status@broadcast
    private static final Pattern JID_PATTERN = Pattern.compile("[\\w.:-]+@[a-z]+(\\.[a-z]+)*");

    public static final String waSuffix = "@s.whatsapp.net";
    public static final String waStatusBroadcast = "status@broadcast";
    public static final String waBroadcastSuffix = "@broadcast";
    public static final String waGroupSuffix = "@g.us";
    public static final String waStatusSuffix = "@status";
    public static final String waNewsletterSuffix = "@newsletter";
    public static final String lidSuffix = "@lid";

    // domains whose user part is the phone number of the account ("c.us" is the
    // legacy form of "s.whatsapp.net" and "hosted" is used by cloud hosted devices).
    // The others identify LIDs, groups, channels, bots, broadcast lists...
    private static final Set<String> PHONE_DOMAINS = Set.of("s.whatsapp.net", "c.us", "status", "hosted");

    // user[.agent][:device], e.g. 5561999999999.0:12
    private static final Pattern PHONE_JID_USER = Pattern.compile("([1-9][0-9]{6,14})([._][0-9]+)?(:[0-9]+)?");

    private String id;

    private String suffix;

    private String status;

    private String displayName;

    private String givenName;

    private String waName;

    private String sortName;

    private String nickName;

    private String username;

    private byte[] avatar;

    private String avatarPath;
    
    private boolean deleted = false;

    /**
     * Checks if the id is a well formed JID, used to discard partially overwritten
     * records recovered from deleted space.
     */
    public static boolean isValidJid(String id) {
        return id != null && JID_PATTERN.matcher(id).matches();
    }

    /**
     * Returns the phone number (with the "+" prefix) of a JID, or null if the JID
     * is not phone based (LIDs, groups, channels, bots...) or if its user part is
     * not a possible international number (e.g. 0@s.whatsapp.net or short codes).
     */
    public static String getPhoneNumber(String jid) {
        if (jid == null) {
            return null;
        }
        jid = jid.strip();
        int idx = jid.lastIndexOf('@');
        if (idx <= 0 || !PHONE_DOMAINS.contains(jid.substring(idx + 1))) {
            return null;
        }
        Matcher m = PHONE_JID_USER.matcher(jid.substring(0, idx));
        return m.matches() ? "+" + m.group(1) : null;
    }

    public WAContact(String id) {
        updateId(id);
    }

    /**
     * @return the phone number of this contact (see {@link #getPhoneNumber(String)})
     */
    public String getPhoneNumber() {
        return getPhoneNumber(getFullId());
    }

    public String getId() {
        return id;
    }

    public void updateId(String id) {
        if (id != null) {
            String[] idSplit = id.split("@", 2);
            this.id = idSplit[0].trim();
            this.suffix = idSplit.length > 1 ? idSplit[1].trim() : "";
        } else {
            this.id = this.suffix = "";
        }
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getDisplayName() {
        return displayName;
    }

    public void setDisplayName(String displayName) {
        this.displayName = displayName;
    }

    public String getGivenName() {
        return givenName;
    }

    public void setGivenName(String givenName) {
        this.givenName = givenName;
    }

    public String getWaName() {
        return waName;
    }

    public void setWaName(String waName) {
        this.waName = waName;
    }

    public String getSortName() {
        return sortName;
    }

    public void setSortName(String sortName) {
        this.sortName = sortName;
    }

    public String getNickName() {
        return nickName;
    }

    public void setNickName(String nickName) {
        this.nickName = nickName;
    }

    /**
     * @return the WhatsApp username, without the "@" prefix
     */
    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        username = username != null ? username.strip() : null;
        this.username = username != null && !username.isEmpty() ? StringUtils.removeStart(username, "@") : null;
    }

    public String getName() {
        return StringUtils.firstNonBlank(displayName, waName, givenName, nickName, id);

    }

    public String getTitle() {
        return "WhatsApp Contact: " + getName(); //$NON-NLS-1$
    }

    public byte[] getAvatar() {
        return avatar;
    }

    public void setAvatar(byte[] avatar) {
        this.avatar = avatar;
    }

    public String getFullId() {
        if (id == null || id.isBlank()) {
            return "";
        }
        return id.strip() + (!suffix.isBlank() ? "@" + suffix.strip() : ""); //$NON-NLS-1$
    }

    public String getAvatarPath() {
        return avatarPath;
    }

    public void setAvatarPath(String avatarPath) {
        this.avatarPath = avatarPath;
    }
    
    public boolean isDeleted() {
        return deleted;
    }
    
    public void setDeleted(boolean deleted) {
        this.deleted = deleted;
    }

    @Override
    public boolean equals(Object o) {
        // If the object is compared with itself then return true 
        if (o == this) {
            return true;
        }
 
        if (o == null || !(o instanceof WAContact)) {
            return false;
        }
         
        WAContact c = (WAContact) o;
         

        return this.getFullId().equals(c.getFullId());

    }

    @Override
    public int hashCode() {
        return this.getFullId().hashCode();
    }

    @Override
    public String toString() {
        // for debug
        return getName() + " (" + getFullId() + ")";
    }

    public boolean matches(WAContact o) {
        if (id != null && o.id != null && id.equals(o.id)) {
            return true;
        }
        return true;
    }
}
