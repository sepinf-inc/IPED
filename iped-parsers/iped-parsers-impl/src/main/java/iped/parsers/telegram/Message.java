/*
 * Copyright 2020-2020, João Vitor de Sá Hauck
 * 
 * This file is part of Indexador e Processador de Evidencias Digitais (IPED).
 *
 * IPED is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * IPED is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with IPED.  If not, see <http://www.gnu.org/licenses/>.
 */
package iped.parsers.telegram;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Map;

import dpf.ap.gpinf.interfacetelegram.MessageInterface;
import dpf.ap.gpinf.interfacetelegram.PhotoData;
import iped.data.IItemReader;
import iped.parsers.util.ChildPornHashLookup;
import iped.parsers.util.HashUtils;

public class Message implements MessageInterface {
    private long id;
    private String mediaHash = null;
    private IItemReader mediaItem = null;
    private String mediaName = null;
    private String mediaExt = null;
    private String mediaComment = null;
    boolean fromMe = false;
    private String type = null;
    private Contact from = null;
    private Chat chat = null;
    private String data = null;
    private Date timeStamp = null;
    private String mediaMime = null;
    private boolean link = false;
    private byte[] linkImage = null;
    private byte[] thumb = null;
    private String hashThumb = null;
    private List<PhotoData> names = null;
    private long mediaSize = 0;
    private long toId = 0;
    private Double latitude = null;
    private Double longitude = null;
    private List<String> childPornSets;
    private String url;
    private String linkTitle;
    private PoolData poolData;
    private boolean isDeleted = false;
    private String recoveryString = null;
    private int expiredMedia = -1;
    private int  selfDestructTimer;
    private List<Reaction> reactions;
    private boolean forwarded;
    private Contact forwardedFrom;
    private String forwardedFromName;
    private Date forwardedDate;
    private boolean reply;
    private long replyToId;
    private String quoteText;
    private Message quotedMessage;
    private MessageStatus status;
    private Map<String, String> decodedFields = Collections.emptyMap();
    private Date editDate;

    public enum MessageStatus {
        UNSENT, SENT, VIEWED
    }

    public long getId() {
        return id;
    }

    public void setId(long id) {
        this.id = id;
    }

    public String getMediaHash() {
        return mediaHash;
    }

    public void setMediaHash(String mediaHash) {
        if (HashUtils.isValidHash(mediaHash)) {
            this.mediaHash = mediaHash;
            childPornSets = ChildPornHashLookup.lookupHashAndMerge(mediaHash, childPornSets);
        }
    }

    public String getMediaFile() {
        throw new UnsupportedOperationException("Use getMediaItem() instead");
    }

    public void setMediaFile(String mediaFile) {
        throw new UnsupportedOperationException("Use setMediaItem() instead");
    }

    public IItemReader getMediaItem() {
        return this.mediaItem;
    }

    public void setMediaItem(IItemReader mediaItem) {
        this.mediaItem = mediaItem;
    }

    public boolean isFromMe() {
        return fromMe;
    }

    public void setFromMe(boolean fromMe) {
        this.fromMe = fromMe;
    }

    public Message(long id, Chat c) {
        this.id = id;
        setChat(c);
    }

    public Contact getFrom() {
        return from;
    }

    public void setFrom(Contact from) {
        this.from = from;
    }

    public Chat getChat() {
        return chat;
    }

    public void setChat(Chat chat) {
        this.chat = chat;
    }

    public String getData() {
        return data;
    }

    public void setData(String data) {
        this.data = data;
    }

    public Date getTimeStamp() {
        return timeStamp;
    }

    public void setTimeStamp(Date timeStamp) {
        this.timeStamp = timeStamp;
    }

    public String getMediaMime() {
        return mediaMime;
    }

    public void setMediaMime(String mediaMime) {
        this.mediaMime = mediaMime;
    }

    public boolean isLink() {
        return link;
    }

    public void setLink(boolean link) {
        this.link = link;
    }

    public byte[] getLinkImage() {
        return linkImage;
    }

    public void setLinkImage(byte[] linkImage) {
        this.linkImage = linkImage;
    }

    public byte[] getThumb() {
        return thumb;
    }

    public void setThumb(byte[] thumb) {
        this.thumb = thumb;
    }

    public String getHashThumb() {
        return hashThumb;
    }

    public void setHashThumb(String hashThumb) {
        this.hashThumb = hashThumb;
    }

    public String getMediaName() {
        return mediaName;
    }

    public void setMediaName(String mediaName) {
        this.mediaName = mediaName;
    }

    public void setMediaExtension(String trueExtension) {
        this.mediaExt = trueExtension;
    }

    public String getMediaExtension() {
        return this.mediaExt;
    }

    public String getType() {
        return type;
    }

    public void setType(String type) {
        this.type = type;
    }

    public List<PhotoData> getNames() {
        return names;
    }

    public void setNames(List<PhotoData> names) {
        this.names = names;
    }

    public long getMediaSize() {
        return mediaSize;
    }

    public void setMediaSize(long mediaSize) {
        this.mediaSize = mediaSize;
    }

    public String getMediaComment() {
        return mediaComment;
    }

    public void setMediaComment(String mediaComment) {
        this.mediaComment = mediaComment;
    }

    public long getToId() {
        return toId;
    }

    public void setToId(long toId) {
        this.toId = toId;
    }

    public boolean isPhoneCall() {
        return MapTypeMSG.PHONE_CALL_STRING.equals(type);
    }

    public Double getLatitude() {
        return latitude;
    }

    public void setLatitude(Double latitude) {
        this.latitude = latitude;
    }

    public Double getLongitude() {
        return longitude;
    }

    public void setLongitude(Double longitude) {
        this.longitude = longitude;
    }

    public List<String> getChildPornSets() {
        return childPornSets == null ? Collections.emptyList() : childPornSets;
    }

    public void addChildPornSets(Collection<String> sets) {
        this.childPornSets.addAll(sets);
    }

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = url;
    }

    public String getLinkTitle() {
        return linkTitle;
    }

    public void setLinkTitle(String linkTitle) {
        this.linkTitle = linkTitle;
    }

    public PoolData getPoolData() {
        return poolData;
    }

    public void setPoolData(PoolData poolData) {
        this.poolData = poolData;
    }

    public boolean isDeleted() {
        return isDeleted;
    }

    public void setDeleted(boolean isDeleted) {
        this.isDeleted = isDeleted;
    }

    public String getRecoveryString() {
        return recoveryString;
    }

    public void setRecoveryString(String recoveryString) {
        this.recoveryString = recoveryString;
    }

    public int getExpiredMedia() {
        return expiredMedia;
    }

    public void setExpiredMedia(int expiredMedia) {
        this.expiredMedia = expiredMedia;
    }

    public int getSelfDestructTimer() {
        return selfDestructTimer;
    }

    public void setSelfDestructTimer(int selfDestructTimer) {
        this.selfDestructTimer = selfDestructTimer;
    }

    public List<Reaction> getReactions() {
        return reactions == null ? Collections.emptyList() : reactions;
    }

    public void addReaction(Reaction reaction) {
        if (reactions == null) {
            reactions = new ArrayList<>();
        }
        reactions.add(reaction);
    }

    public boolean isForwarded() {
        return forwarded;
    }

    public void setForwarded(boolean forwarded) {
        this.forwarded = forwarded;
    }

    /** Original sender of a forwarded message, or null when hidden or unknown. */
    public Contact getForwardedFrom() {
        return forwardedFrom;
    }

    public void setForwardedFrom(Contact forwardedFrom) {
        this.forwardedFrom = forwardedFrom;
    }

    /** Name of the original sender when its account is hidden, or null. */
    public String getForwardedFromName() {
        return forwardedFromName;
    }

    public void setForwardedFromName(String forwardedFromName) {
        this.forwardedFromName = forwardedFromName;
    }

    /** Date of the original message, or null. */
    public Date getForwardedDate() {
        return forwardedDate;
    }

    public void setForwardedDate(Date forwardedDate) {
        this.forwardedDate = forwardedDate;
    }

    public boolean isReply() {
        return reply;
    }

    public void setReply(boolean reply) {
        this.reply = reply;
    }

    /** Id of the replied message in the same chat, or 0. */
    public long getReplyToId() {
        return replyToId;
    }

    public void setReplyToId(long replyToId) {
        this.replyToId = replyToId;
    }

    /** Quoted part of the replied message, or null when the whole message is replied. */
    public String getQuoteText() {
        return quoteText;
    }

    public void setQuoteText(String quoteText) {
        this.quoteText = quoteText;
    }

    /** Replied message, or null when it was not found. */
    public Message getQuotedMessage() {
        return quotedMessage;
    }

    public void setQuotedMessage(Message quotedMessage) {
        this.quotedMessage = quotedMessage;
    }

    /** Status of an outgoing message, or null when unknown. */
    /** Fields decoded by telegram-decoder that have no standard property, see {@link DecodedFields}. */
    public Map<String, String> getDecodedFields() {
        return decodedFields;
    }

    public void setDecodedFields(Map<String, String> decodedFields) {
        this.decodedFields = decodedFields;
    }

    public MessageStatus getStatus() {
        return status;
    }

    public void setStatus(MessageStatus status) {
        this.status = status;
    }

    /** Date of the last edit of the message, or null when it was not edited. */
    public Date getEditDate() {
        return editDate;
    }

    public void setEditDate(Date editDate) {
        this.editDate = editDate;
    }
}

class PoolData {
    private final String title;
    private final List<String> options = new ArrayList<String>();

    public PoolData(String title) {
        this.title = title;
    }

    public void add(String option) {
        options.add(option);
    }

    public String getTitle() {
        return title;
    }

    public String[] getOptions() {
        return options.toArray(new String[0]);
    }
}