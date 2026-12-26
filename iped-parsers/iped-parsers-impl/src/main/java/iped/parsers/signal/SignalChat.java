package iped.parsers.signal;

import java.util.ArrayList;
import java.util.List;

public class SignalChat {

    private boolean listed = true;

    private long id;
    private SignalContact contact;
    private String groupTitle;
    private List<SignalMessage> messages = new ArrayList<>();
    private List<SignalContact> participants = new ArrayList<>();
    // Group details from the groups table and its DecryptedGroup
    private String groupDescription;
    private java.util.Date groupCreatedOnDevice;
    private List<SignalContact> admins = new ArrayList<>();
    private List<String> invited = new ArrayList<>();
    private List<String> requesting = new ArrayList<>();

    /** False when Signal no longer lists the conversation, e.g. the user removed it. */
    public boolean isListed() { return listed; }
    public void setListed(boolean listed) { this.listed = listed; }

    public long getId() { return id; }
    public void setId(long id) { this.id = id; }

    public SignalContact getContact() { return contact; }
    public void setContact(SignalContact contact) { this.contact = contact; }

    public String getGroupTitle() { return groupTitle; }
    public void setGroupTitle(String groupTitle) { this.groupTitle = groupTitle; }

    public List<SignalMessage> getMessages() { return messages; }
    public void setMessages(List<SignalMessage> messages) { this.messages = messages; }

    public List<SignalContact> getParticipants() { return participants; }

    public String getGroupDescription() { return groupDescription; }
    public void setGroupDescription(String groupDescription) { this.groupDescription = groupDescription; }

    /** When the group's row was created on this device (groups.timestamp). */
    public java.util.Date getGroupCreatedOnDevice() { return groupCreatedOnDevice; }
    public void setGroupCreatedOnDevice(java.util.Date date) { this.groupCreatedOnDevice = date; }

    public List<SignalContact> getAdmins() { return admins; }

    /** Pending invitations, by name or service id. */
    public List<String> getInvited() { return invited; }

    /** Requests to join through the group link, by name or service id. */
    public List<String> getRequesting() { return requesting; }

    public boolean isGroupChat() {
        return contact != null && contact.isGroup();
    }

    public String getTitle() {
        if (contact != null && contact.isDistributionList()) {
            // Outgoing stories are kept in the thread of their distribution list
            String name = contact.getDistributionListName();
            return "Signal Stories - " + (name != null ? name : contact.getFullId());
        }
        if (isGroupChat()) {
            String title = "Signal Group";
            if (groupTitle != null && !groupTitle.isBlank())
                title += " - " + groupTitle.strip();
            return title;
        }
        return "Signal Chat - " + (contact != null ? contact.getFullId() : "Unknown");
    }
}
