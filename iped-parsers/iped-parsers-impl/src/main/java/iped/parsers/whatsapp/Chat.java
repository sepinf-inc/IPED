package iped.parsers.whatsapp;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 *
 * @author Fabio Melo Pfeifer <pfeifer.fmp@pf.gov.br>
 */
public class Chat {

    private long id;
    private final WAContact remote;
    private String subject;
    private List<Message> messages = new ArrayList<>();
    private String title;
    private boolean isGroupChat;
    private boolean isChannelChat;
    private boolean isBroadcast;
    private boolean isDeleted;

    private String recoveredFrom;

    private Set<WAContact> groupMembers = new HashSet<>();
    private Set<WAContact> groupAdmins = new HashSet<>();
    private Set<WAContact> listedGroupMembers = Collections.emptySet();

    private boolean isOwnerAdmin;

    public Chat(WAContact remote) {
        this.remote = remote;
        if (remote != null && remote.getFullId().equals(WAContact.waStatusBroadcast)) {
            setBroadcast(true);
        }
    }

    /**
     * Creates a copy of a chat, with its own list of messages (the messages
     * themselves are shared), so the copy can be changed without affecting the
     * original chat, which may be in use by other threads.
     */
    public Chat(Chat other) {
        this.id = other.id;
        this.remote = other.remote;
        this.subject = other.subject;
        this.messages = new ArrayList<>(other.messages);
        this.title = other.title;
        this.isGroupChat = other.isGroupChat;
        this.isChannelChat = other.isChannelChat;
        this.isBroadcast = other.isBroadcast;
        this.isDeleted = other.isDeleted;
        this.recoveredFrom = other.recoveredFrom;
        this.groupMembers = new HashSet<>(other.groupMembers);
        this.groupAdmins = new HashSet<>(other.groupAdmins);
        this.listedGroupMembers = other.listedGroupMembers;
        this.isOwnerAdmin = other.isOwnerAdmin;
    }

    /**
     * @return the id
     */
    public long getId() {
        return id;
    }

    /**
     * @param id
     *            the id to set
     */
    public void setId(long id) {
        this.id = id;
    }

    /**
     * @return the subject
     */
    public String getSubject() {
        return subject;
    }

    /**
     * @param subject
     *            the subject to set
     */
    public void setSubject(String subject) {
        this.subject = subject;
    }

    public String getPrintId() {
        return remote.getId();
    }

    /**
     * @return the messages
     */
    public List<Message> getMessages() {
        return messages;
    }

    public void add(Message message) {
        messages.add(message);
    }

    /**
     * @param messages
     *            the messages to set
     */
    public void setMessages(List<Message> messages) {
        this.messages = messages;
    }

    public boolean isGroupChat() {
        return isGroupChat;
    }

    public void setGroupChat(boolean isGroupChat) {
        this.isGroupChat = isGroupChat;
    }

    public boolean isChannelChat() {
        return isChannelChat;
    }

    public void setChannelChat(boolean isChannelChat) {
        this.isChannelChat = isChannelChat;
    }

    public boolean isGroupOrChannelChat() {
        return isGroupChat || isChannelChat;
    }

    public boolean isBroadcast() {
        return isBroadcast;
    }

    public void setBroadcast(boolean isBroadcast) {
        this.isBroadcast = isBroadcast;
    }

    public String getTitle() {
        if (title == null) {
            title = "WhatsApp ";
            if (isChannelChat()) {
                title += "Channel";
                if (getSubject() != null && !getSubject().isBlank()) {
                    title += " - " + getSubject().strip();
                }
            } else if (isGroupChat()) {
                title += "Group";
                if (getSubject() != null && !getSubject().isBlank()) {
                    title += " - " + getSubject().strip();
                }
            } else {
                if (isBroadcast()) {
                    title += "Status";
                } else {
                    title += "Chat";
                }
                if (remote != null && remote.getName() != null
                        && (getPrintId() == null || !remote.getName().strip().equals(getPrintId().strip()))) {
                    title += " - " + remote.getName().strip(); //$NON-NLS-1$
                }
            }
            String printId = getPrintId();
            if (printId != null && !printId.isBlank() && !printId.equals("0")) {
                title += " - " + printId.strip();
            }
        }
        return title;
    }

    public WAContact getRemote() {
        return remote;
    }

    public String getRecoveredFrom() {
        return recoveredFrom;
    }

    public void setRecoveredFrom(String recoveredFrom) {
        this.recoveredFrom = recoveredFrom;
    }

    public Set<WAContact> getGroupMembers() {
        return groupMembers;
    }

    /**
     * @return only the members listed in the group members table of the database.
     *         {@link #getGroupMembers()} also has the contacts found in the messages,
     *         which may have left the group. Empty if the list is not available.
     */
    public Set<WAContact> getListedGroupMembers() {
        return listedGroupMembers;
    }

    public void setListedGroupMembers(Set<WAContact> listedGroupMembers) {
        this.listedGroupMembers = Collections.unmodifiableSet(new HashSet<>(listedGroupMembers));
    }

    public Set<WAContact> getGroupAdmins() {
        return groupAdmins;
    }

    public boolean isOwnerAdmin() {
        return isOwnerAdmin;
    }

    public void setOwnerAdmin(boolean isOwnerAdmin) {
        this.isOwnerAdmin = isOwnerAdmin;
    }

    public void setDeleted(boolean isDeleted) {
        this.isDeleted = isDeleted;
    }

    public boolean isDeleted() {
        return isDeleted;
    }
}
