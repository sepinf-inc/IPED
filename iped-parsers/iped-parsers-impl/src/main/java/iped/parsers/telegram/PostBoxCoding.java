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

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.LongFunction;

import org.apache.commons.codec.binary.Hex;
import org.apache.commons.codec.digest.MurmurHash3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import dpf.ap.gpinf.interfacetelegram.PhotoData;

/**
 * @author ADMHauck
 * @author Wladimir Leite
 */
public class PostBoxCoding {

    private static final Logger logger = LoggerFactory.getLogger(PostBoxCoding.class);

    private static final int tInt32 = 0;
    private static final int tInt64 = 1;
    private static final int tBool = 2;
    private static final int tDouble = 3;
    private static final int tString = 4;
    private static final int tObject = 5;
    private static final int tInt32Array = 6;
    private static final int tInt64Array = 7;
    private static final int tObjectArray = 8;
    private static final int tObjectDictionary = 9;
    private static final int tBytes = 10;
    private static final int tNil = 11;
    private static final int tStringArray = 12;
    private static final int tBytesArray = 13;

    private static final int minTimestamp = 631152000;

    // Objects are identified by the hash of their class name in Telegram source code.
    // Reference:
    // https://github.com/TelegramMessenger/Telegram-iOS/blob/master/submodules/MurMurHash32/Sources/MurMurHash32.m
    private static final int typeHashSeed = -137723950;

    private static final int editedMessageAttributeHash = typeHash("EditedMessageAttribute");
    private static final int replyMessageAttributeHash = typeHash("ReplyMessageAttribute");
    private static final int quotedReplyMessageAttributeHash = typeHash("QuotedReplyMessageAttribute");
    private static final int reactionsMessageAttributeHash = typeHash("ReactionsMessageAttribute");

    // StoreMessageFlags of Message.swift
    private static final int FLAG_UNSENT = 1;
    private static final int FLAG_FAILED = 2;
    private static final int FLAG_SENDING = 32;

    private static final ObjectMapper jsonMapper = new ObjectMapper();

    private byte[] data;

    private int offset;

    private LongFunction<Contact> contacts = Contact::new;

    private Contact account;

    // Values of the last message read
    private Long messageRef;
    private Long replyRef;
    private long replyPeerId;
    private int namespace;
    private int messageId;
    private int timestamp;
    private int flags;

    private static final byte header[] = Base64.getDecoder().decode(
            "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDACgcHiMeGSgjISMtKygwPGRBPDc3PHtYXUlkkYCZlo+AjIqgtObDoKrarYqMyP/L2u71////m8H////6/+b9//j/2wBDASstLTw1PHZBQXb4pYyl+Pj4+Pj4+Pj4+Pj4+Pj4+Pj4+Pj4+Pj4+Pj4+Pj4+Pj4+Pj4+Pj4+Pj4+Pj4+Pj4+Pj/wAARCAAAAAADASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9oADAMBAAIRAxEAPwA=");

    public PostBoxCoding() {
    }

    public PostBoxCoding(byte[] data) {
        setData(data);
    }

    public byte[] getData() {
        return data;
    }

    public void setData(byte[] data) {
        this.data = data;
    }

    /** Sets how the contacts referenced by the messages (forwards and reactions) are obtained from their ids. */
    public void setContacts(LongFunction<Contact> contacts) {
        this.contacts = contacts;
    }

    /** Sets the owner of the account, used in the reactions of the user that have no author stored. */
    public void setAccount(Contact account) {
        this.account = account;
    }

    /**
     * Reference of the last message read inside its chat, or null if the key has no message id. It has the same
     * format of {@link #getReplyRef()}.
     */
    public Long getMessageRef() {
        return messageRef;
    }

    /** Reference of the message replied by the last message read, or null if it is not a reply to a known message. */
    public Long getReplyRef() {
        return replyRef;
    }

    /** Chat of the message replied by the last message read, or 0 if unknown. */
    public long getReplyPeerId() {
        return replyPeerId;
    }

    /** True if the last message read was not sent: it is waiting to be sent, being sent or failed. */
    public boolean isUnsent() {
        return (flags & (FLAG_UNSENT | FLAG_FAILED | FLAG_SENDING)) != 0;
    }

    /** True if the last message read is before or at the last message read by the other side of the chat. */
    public Boolean isRead(ReadState state) {
        return state == null || messageRef == null ? null : state.isRead(namespace, messageId, timestamp);
    }

    private static long toRef(int namespace, int id) {
        // Same value written in the "i" field of ReplyMessageAttribute
        return (namespace & 0xFFFFFFFFL) | ((long) id << 32);
    }

    /**
     * Read state of a chat, from MessageHistoryReadStateTable.swift. Cloud messages are compared by id and messages of
     * secret chats by date.
     */
    public static class ReadState {
        private final Map<Integer, Integer> maxOutgoingReadIds = new HashMap<>();
        private int maxOutgoingReadTimestamp = -1;

        Boolean isRead(int namespace, int id, int timestamp) {
            Integer maxId = maxOutgoingReadIds.get(namespace);
            if (maxId != null) {
                return id <= maxId;
            }
            if (maxOutgoingReadTimestamp >= 0) {
                return timestamp <= maxOutgoingReadTimestamp;
            }
            return null;
        }
    }

    /** Reads a value of the read state table. Returns null if it is truncated. */
    public ReadState readReadState() {
        ReadState state = new ReadState();
        int count = readInt32();
        for (int i = 0; i < count; i++) {
            if (offset + 5 > data.length) {
                return null;
            }
            int namespaceId = readInt32();
            byte kind = readNextByte();
            if (kind == 0) {
                if (offset + 20 > data.length) {
                    return null;
                }
                // max incoming read id
                offset += 4;
                state.maxOutgoingReadIds.put(namespaceId, readInt32());
                // max known id, count and flags
                offset += 12;
            } else {
                if (offset + 48 > data.length) {
                    return null;
                }
                // max incoming read index: timestamp, peer id, namespace and id
                offset += 20;
                state.maxOutgoingReadTimestamp = Math.max(state.maxOutgoingReadTimestamp, readInt32());
                // rest of the max outgoing read index, count and flags
                offset += 24;
            }
        }
        return state;
    }

    private int readInt32() {
        return readInt32(true);
    }

    private long readInt64() {
        return readInt64(true);
    }

    private int readInt32(boolean bigEndian) {
        try {
            int i = 0;
            byte len = 4;
            for (int j = 0; j < len; j++) {
                int a = data[offset++] & 0xFF;
                if (bigEndian) {
                    i |= (a << (j * 8));
                } else {
                    i |= (a << ((len - j - 1) * 8));
                }
            }
            return i;
        } catch (Exception e) {
            e.printStackTrace();
        }
        return 0;
    }

    private long readInt64(boolean bigEndian) {
        try {
            long i = 0;
            byte len = 8;
            for (int j = 0; j < len; j++) {
                long a = data[offset++] & 0xFF;
                if (bigEndian) {
                    i |= (a << (j * 8L));
                } else {
                    i |= (a << ((len - j - 1) * 8L));
                }
            }
            return i;
        } catch (Exception e) {
            e.printStackTrace();
        }
        return 0;
    }

    private String readString() {
        int len = readInt32();
        return readString(len);
    }

    private String readKeyString() {
        int len = readNextByte() & 0xFF;
        return readString(len);
    }

    private String readString(int len) {
        if (offset + len > data.length || len == 0) {
            return null;
        }
        String str = new String(data, offset, len, StandardCharsets.UTF_8);
        offset += len;
        return str;
    }

    static int typeHash(String typeName) {
        byte[] bytes = typeName.getBytes(StandardCharsets.UTF_8);
        return MurmurHash3.hash32x86(bytes, 0, bytes.length, typeHashSeed);
    }

    private static boolean testbit(int data, int bit) {
        return (data & (1 << bit)) != 0;
    }

    /**
     * Converts an iOS Postbox peer id to the Telegram user id. The peer id keeps
     * the 32 low bits of the user id in bits 0-31, the namespace in bits 32-34 and
     * the high part of the user id from bit 35 on.
     */
    public static long peerIdToUserId(long peerId) {
        long lowBits = peerId & 0xFFFFFFFFL;
        long highBits = (peerId >>> 35) & 0xFFFFFFFFL;
        return (highBits << 32) | lowBits;
    }

    @SuppressWarnings("unused")
    private void readForwardInfo(byte forwardInfoFlags, Message m) {
        long forwardAuthorId = readInt64();
        int forwardDate = readInt32();
        long sourceId = 0;
        String authorSignature = null;
        if (testbit(forwardInfoFlags, 1)) {
            sourceId = readInt64();
        }

        if (testbit(forwardInfoFlags, 2)) {
            long MessagePeerId = readInt64();
            int forwardSourceMessageNamespace = readInt32();
            int forwardSourceMessageId = readInt32();
        }

        if (testbit(forwardInfoFlags, 3)) {
            authorSignature = readString();
        }

        if (testbit(forwardInfoFlags, 4)) {
            String psaType = readString();
        }

        if (testbit(forwardInfoFlags, 5)) {
            int flags = readInt32();
        }

        m.setForwarded(true);
        // The author is not stored when it hides its account: only the name (signature) is known
        long fromId = forwardAuthorId != 0 ? forwardAuthorId : sourceId;
        if (fromId != 0) {
            m.setForwardedFrom(contacts.apply(fromId));
        }
        m.setForwardedFromName(authorSignature);
        if (forwardDate > 0) {
            m.setForwardedDate(Date.from(Instant.ofEpochSecond(forwardDate)));
        }
    }

    private List<byte[]> readArray() {
        int nel = readInt32();
        ArrayList<byte[]> els = new ArrayList<>();
        for (int i = 0; i < nel; i++) {
            int size = readInt32();
            if (offset + size <= data.length) {
                els.add(Arrays.copyOfRange(data, offset, offset + size));
                offset += size;
            }
        }
        return els;
    }

    private List<byte[]> readArray(int size) {
        int nel = readInt32();
        ArrayList<byte[]> els = new ArrayList<>();
        for (int i = 0; i < nel; i++) {
            if (offset + size <= data.length) {
                els.add(Arrays.copyOfRange(data, offset, offset + size));
                offset += size;
            }
        }
        return els;
    }

    private long[] readInt64Array() {
        int nel = readInt32();
        long els[] = new long[nel];
        for (int i = 0; i < nel; i++) {
            long val = readInt64();
            els[i] = val;
        }
        return els;
    }

    private List<PhotoData> getPhotos(PostBoxObject[] arr) {
        Set<PhotoData> photos = new HashSet<>();

        for (PostBoxObject a : arr) {
            PostBoxObject photo = a.getPostBoxObject("r");
            if (photo != null) {
                long id = photo.getLong("i");
                long volume = photo.getLong("v");
                int local = photo.getInteger("l");
                long size = photo.getInteger("n");
                if (size == 0) {
                    size = photo.getLong("n64");
                }

                if (id != 0) {
                    Photo p = new Photo();
                    p.setName(String.valueOf(id));
                    p.setSize(size);
                    photos.add(p);
                }

                if (volume != 0 && local != 0) {
                    Photo p = new Photo();
                    p.setName(volume + "_" + local);
                    p.setSize(size);
                    photos.add(p);
                }
            }
        }

        return new ArrayList<PhotoData>(photos);
    }

    private void readPeersIds(Message m, byte[] d) {
        if (m == null || d == null)
            return;
        PostBoxCoding peersDec = new PostBoxCoding(d);
        long peers[] = peersDec.readInt64Array();

        String message = m.getData();
        if (message == null) {
            message = "Id ";
        }
        boolean first = true;
        for (long peer : peers) {
            if (!first) {
                message += ", ";
            } else {
                first = false;
            }
            message += peer;
        }
        m.setData(message);
    }

    private byte readNextByte() {
        if (offset < data.length) {
            return data[offset++];
        }
        return 0;
    }

    private static byte[] decodeThumb(byte[] thumb) {
        // See https://github.com/TelegramMessenger/Telegram-iOS/blob/master/submodules/TinyThumbnail/Sources/TinyThumbnail.swift
        byte thumbImg[] = new byte[header.length + thumb.length - 1];
        System.arraycopy(header, 0, thumbImg, 0, header.length);

        byte width = thumb[1];
        byte height = thumb[2];
        for (int i = 3; i < thumb.length; i++) {
            thumbImg[header.length + i - 3] = thumb[i];
        }
        thumbImg[164] = width;
        thumbImg[166] = height;
        thumbImg[thumbImg.length - 2] = (byte) 0xFF;
        thumbImg[thumbImg.length - 1] = (byte) 0xD9;
        return thumbImg;
    }

    private static void loadThumb(PostBoxObject obj, Message m) {
        byte[] itd = obj.getBytes("itd");
        if (itd != null && itd.length > 0) {
            byte[] thumb = decodeThumb(itd);
            if (m.getThumb() == null || thumb.length > m.getThumb().length) {
                m.setThumb(thumb);
            }
        }
    }

    private void readAttributes(Message m, List<byte[]> attrs) {
        // References:
        // https://github.com/TelegramMessenger/Telegram-iOS/blob/master/submodules/TelegramCore/Sources/SyncCore/SyncCore_EditedMessageAttribute.swift
        // https://github.com/TelegramMessenger/Telegram-iOS/blob/master/submodules/TelegramCore/Sources/SyncCore/SyncCore_ReplyMessageAttribute.swift
        // https://github.com/TelegramMessenger/Telegram-iOS/blob/master/submodules/TelegramCore/Sources/SyncCore/SyncCore_ReactionsMessageAttribute.swift
        for (byte[] b : attrs) {
            // Each attribute is a root object: key "_", object type and the type hash
            if (b.length < 11 || b[0] != 1 || b[1] != '_' || b[2] != tObject) {
                continue;
            }
            PostBoxCoding coding = new PostBoxCoding(b);
            coding.offset = 3;
            int hash = coding.readInt32();
            if (hash != editedMessageAttributeHash && hash != replyMessageAttributeHash && hash != quotedReplyMessageAttributeHash
                    && hash != reactionsMessageAttributeHash) {
                continue;
            }
            coding.offset = 0;
            PostBoxObject attr = coding.readPostBoxObject(true).getPostBoxObject("_");
            if (attr == null) {
                continue;
            }
            if (hash == editedMessageAttributeHash) {
                // Hidden edits are changes not made by the user (e.g. reactions)
                boolean hidden = attr.getInteger("h") != 0;
                int date = attr.getInteger("d");
                if (!hidden && date > 0) {
                    m.setEditDate(Date.from(Instant.ofEpochSecond(date)));
                }
            } else if (hash == replyMessageAttributeHash) {
                m.setReply(true);
                if (attr.has("i")) {
                    replyRef = attr.getLong("i");
                    replyPeerId = attr.getLong("p");
                }
                String quote = readQuoteText(attr);
                if (attr.getBoolean("iq", quote != null)) {
                    m.setQuoteText(quote);
                }
            } else if (hash == quotedReplyMessageAttributeHash) {
                // Reply to a message of another chat: only the quoted text is stored
                m.setReply(true);
                m.setQuoteText(readQuoteText(attr));
            } else {
                readReactions(m, attr);
            }
        }
    }

    /** The quote is stored as the JSON of EngineMessageReplyQuote. */
    private static String readQuoteText(PostBoxObject attr) {
        byte[] quote = attr.getBytes("qu");
        if (quote != null && quote.length > 0) {
            try {
                JsonNode text = jsonMapper.readTree(quote).get("t");
                if (text != null && text.isTextual() && !text.asText().isEmpty()) {
                    return text.asText();
                }
            } catch (Exception e) {
                logger.warn("Invalid quote of Telegram reply: {}", e.toString());
            }
        }
        return null;
    }

    /**
     * Each reaction has its total count, and only the most recent authors are stored: the reactions without a known
     * author are added as a single entry with the remaining count.
     */
    private void readReactions(Message m, PostBoxObject attr) {
        Map<String, Integer> known = new HashMap<>();
        Set<String> mine = new HashSet<>();
        PostBoxObject[] recentPeers = attr.getPostBoxObjectArray("rp");
        if (recentPeers != null) {
            for (PostBoxObject peer : recentPeers) {
                long peerId = peer.getLong("p");
                if (peerId == 0) {
                    continue;
                }
                int ts = peer.getInteger("ts");
                Date date = ts > 0 ? Date.from(Instant.ofEpochSecond(ts)) : null;
                m.addReaction(new Reaction(peer.getString("v"), customEmojiId(peer), isStars(peer), 1, contacts.apply(peerId), date));
                String key = reactionKey(peer);
                known.merge(key, 1, Integer::sum);
                if (peer.getInteger("my") != 0) {
                    mine.add(key);
                }
            }
        }

        // Authors of paid reactions, with the number of stars of each one
        int knownStars = 0;
        PostBoxObject[] topPeers = attr.getPostBoxObjectArray("tp");
        if (topPeers != null) {
            for (PostBoxObject peer : topPeers) {
                int count = peer.getInteger("c");
                if (count <= 0) {
                    continue;
                }
                long peerId = peer.getLong("p");
                Contact from = null;
                if (peerId != 0) {
                    from = contacts.apply(peerId);
                } else if (peer.getBoolean("m", false)) {
                    from = account;
                }
                m.addReaction(new Reaction(null, 0, true, count, from, null));
                knownStars += count;
            }
        }

        PostBoxObject[] reactions = attr.getPostBoxObjectArray("r");
        if (reactions != null) {
            for (PostBoxObject reaction : reactions) {
                String key = reactionKey(reaction);
                boolean stars = isStars(reaction);
                int remaining = reaction.getInteger("c") - (stars ? knownStars : known.getOrDefault(key, 0));
                boolean chosen = reaction.has("cord") || reaction.getInteger("s") != 0;
                if (chosen && !stars && remaining > 0 && account != null && !mine.contains(key)) {
                    m.addReaction(new Reaction(reaction.getString("v"), customEmojiId(reaction), false, 1, account, null));
                    remaining--;
                }
                if (remaining > 0) {
                    m.addReaction(new Reaction(reaction.getString("v"), customEmojiId(reaction), stars, remaining, null, null));
                }
            }
        }
    }

    // A reaction is a Unicode emoji ("v"), a paid reaction ("star") or a custom emoji ("cfid")
    private static boolean isStars(PostBoxObject reaction) {
        return reaction.getString("v") == null && reaction.has("star");
    }

    private static long customEmojiId(PostBoxObject reaction) {
        return reaction.getString("v") == null && !reaction.has("star") ? reaction.getLong("cfid") : 0;
    }

    private static String reactionKey(PostBoxObject reaction) {
        String emoji = reaction.getString("v");
        if (emoji != null) {
            return emoji;
        }
        return isStars(reaction) ? "star" : "cfid:" + reaction.getLong("cfid");
    }

    private void readMedia(Message m) {
        PostBoxObject obj = readPostBoxObject(true);
        PostBoxObject media = obj.getPostBoxObject("_");

        if (media != null) {
            int expiredMedia = media.getInteger("d", -1);
            if (expiredMedia >= 0) {
                // An "expired media" means the sender set a self-destruct timer.
                m.setExpiredMedia(expiredMedia);
                return;
            }

            if (media.getInteger("_rawValue") == 12) {
                int selfDestructTimer = media.getInteger("t");
                if (selfDestructTimer >= 0) {
                    // A self-destruct timer was set.
                    m.setSelfDestructTimer(selfDestructTimer);
                    return;
                }
            }

            loadThumb(media, m);
            String phone = media.getString("pn");
            if (phone != null) {
                String aux = m.getData();
                aux += "Phone: " + phone;
                aux += media.getString("vc");
                m.setData(aux);
            }

            double lat = media.getDouble("la");
            if (lat != 0) {
                double lon = media.getDouble("lo");
                if (lon != 0) {
                    m.setLatitude(lat);
                    m.setLongitude(lon);
                    m.setMediaMime("geo");
                    return;
                }
            }

            Set<PhotoData> photos = new HashSet<>();
            String mimeType = null;
            String url = media.getString("u");
            String linkTitle = media.getString("ti");
            PostBoxObject im = media.getPostBoxObject("im");
            long size = 0;
            int action = 0;
            if (im != null && url != null) {
                // link with image
                PostBoxObject[] sizes = im.getPostBoxObjectArray("r");
                loadThumb(im, m);
                if (sizes != null && sizes.length > 0) {
                    mimeType = "link/image";
                    logger.debug("url: {}", url);
                    photos.addAll(getPhotos(sizes));
                }
            } else {
                PostBoxObject[] sizes = media.getPostBoxObjectArray("r");
                if (sizes != null && sizes.length > 0) {
                    // image
                    mimeType = "image";
                    photos.addAll(getPhotos(sizes));

                } else {
                    // other documents
                    PostBoxObject data = media.getPostBoxObject("r");
                    if (data != null) {
                        loadThumb(data, m);
                        long id = data.getLong("i");
                        if (id == 0) {
                            // case id = fileId
                            id = data.getLong("f");
                        }
                        long volume = data.getLong("v");
                        int local = data.getInteger("l");
                        size = data.getInteger("n");
                        if (size == 0) {
                            size = data.getLong("n64");
                        }
                        String fname = data.getString("fn");

                        action = media.getInteger("_rawValue");
                        mimeType = media.getString("mt");

                        // byte[] thumb = media.getBytes("itd");

                        logger.debug("v: {}", volume);
                        logger.debug("l: {}", local);
                        logger.debug("n: {}", size);
                        logger.debug("action: {}", action);

                        if (fname != null) {
                            Photo p = new Photo();
                            logger.debug("name: {}", fname);
                            p.setName(fname);
                            p.setSize(size);
                            photos.add(p);
                        }

                        if (id != 0) {
                            Photo p = new Photo();
                            logger.debug("name: {}", id);
                            p.setName(String.valueOf(id));
                            p.setSize(size);
                            photos.add(p);

                            if (size > 0) {
                                // Add a fallback in ID searches to find thumbs of videos
                                Photo p2 = new Photo();
                                p2.setName(String.valueOf(id));
                                p2.setSize(-1);
                                photos.add(p2);
                            }
                        }

                        if (volume != 0 && local != 0) {
                            Photo p = new Photo();
                            p.setName(volume + "_" + local);
                            logger.debug("name: {}", p.getName());
                            p.setSize(size);
                            photos.add(p);
                        }

                        if (action == 2 || action == 3) {
                            // add or remove users from group
                            byte[] d = media.getBytes("peerIds");
                            readPeersIds(m, d);
                        }
                    } else {
                        PostBoxObject[] options = media.getPostBoxObjectArray("os");
                        if (options != null) {
                            // telegram pool
                            String title = media.getString("t");
                            if (title != null) {
                                PoolData poolData = new PoolData(title);
                                for (PostBoxObject opt : options) {
                                    if (opt != null) {
                                        String o = opt.getString("t");
                                        if (o != null) {
                                            poolData.add(o);
                                        }
                                    }
                                }
                                m.setPoolData(poolData);
                            }
                        }
                    }
                }
            }

            // m.setThumb(thumb);
            logger.debug("mimeType: {}", mimeType);
            m.setMediaMime(mimeType);
            List<PhotoData> l = new ArrayList<>(photos);
            if (l.size() >= 1) {
                m.setMediaSize(l.get(0).getSize());
            }
            m.setNames(l);
            if (url != null) {
                m.setLink(true);
                if (mimeType == null) {
                    m.setMediaMime("link");
                }
                m.setUrl(url);
                m.setLinkTitle(linkTitle);
            }

            m.setType(MapTypeMSG.decodeMsg(action));
            m.setMediaSize(size);
        }
    }

    @SuppressWarnings("unused")
    public void readMessage(byte[] key, byte[] data, Message m, HashMap<String, byte[]> mediaKey) {
        // Reference:
        // https://github.com/TelegramMessenger/Telegram-iOS/blob/master/submodules/Postbox/Sources/MessageHistoryTable.swift
        // Function readIntermediateEntry
        if (m == null) {
            return;
        }
        this.data = data;
        this.offset = 0;
        this.messageRef = null;
        this.replyRef = null;
        this.replyPeerId = 0;
        this.flags = 0;

        PostBoxCoding pk = new PostBoxCoding(key);
        long peerKey = pk.readInt64(false);
        int namespaceKey = pk.readInt32(false);
        int timestampKey = pk.readInt32(false);

        if (timestampKey < minTimestamp && namespaceKey > minTimestamp) {
            int aux = timestampKey;
            timestampKey = namespaceKey;
            namespaceKey = aux;
        }

        if (key.length >= 20) {
            this.namespace = namespaceKey;
            this.messageId = pk.readInt32(false);
            this.timestamp = timestampKey;
            this.messageRef = toRef(namespace, messageId);
        }

        byte type = readNextByte();
        if (type == tInt32) {

            int stableId = readInt32();
            m.setId(stableId);

            int stableVersion = readInt32();
            byte dataFlags = readNextByte();

            if (testbit(dataFlags, 0)) {
                long globallyUniqueId = readInt64();
            }
            if (testbit(dataFlags, 1)) {
                int globalTags = readInt32();
            }
            if (testbit(dataFlags, 2)) {
                long groupingKey = readInt64();
            }
            if (testbit(dataFlags, 3)) {
                int groupInfo = readInt32();
            }
            if (testbit(dataFlags, 4)) {
                int localTagsValue = readInt32();
            }
            if (testbit(dataFlags, 5)) {
                long threadId = readInt64();
            }

            int flags = readInt32();
            this.flags = flags;

            int tags = readInt32();

            byte forwardInfoFlags = readNextByte();
            if (forwardInfoFlags != 0) {
                readForwardInfo(forwardInfoFlags, m);
            }
            byte hasAuthor = readNextByte();
            if (hasAuthor == 1) {
                long authorId = readInt64();
                m.setFrom(new Contact(authorId));
            }

            String txt = readString();
            m.setData(txt);

            List<byte[]> attrs = readArray();
            readAttributes(m, attrs);
            List<byte[]> embeddedMedia = readArray();
            List<byte[]> referenceMedia = readArray(12);

            boolean incoming = testbit(flags, 2) || testbit(flags, 8);
            m.setFromMe(!incoming);

            for (byte[] b : referenceMedia) {
                // convert from big endian to little endian
                Util.invertByteArray(b, 0, 4);
                Util.invertByteArray(b, 4, 8);

                byte[] mediaBytes = mediaKey.get(Hex.encodeHexString(b));
                if (mediaBytes != null) {
                    PostBoxCoding media = new PostBoxCoding(mediaBytes);
                    media.readMedia(m);
                }
            }

            for (byte[] b : embeddedMedia) {
                if (b != null) {
                    PostBoxCoding media = new PostBoxCoding(b);
                    media.readMedia(m);
                }
            }
        }

        m.setTimeStamp(Date.from(Instant.ofEpochSecond(timestampKey)));
    }

    public long readChatId() {
        long chatId = readInt64(false);
        return chatId;
    }

    public long readAccountId() {
        PostBoxObject obj = readPostBoxObject(true);
        PostBoxObject account = obj.getPostBoxObject("_");
        if (account != null) {
            long peerId = account.getLong("peerId");
            if (peerId != 0) {
                return peerId;
            }
        }
        return 0;
    }

    public void readContact(Contact c) {
        PostBoxObject obj = readPostBoxObject(true);
        PostBoxObject user = obj.getPostBoxObject("_");
        if (user != null) {
            c.setName(user.getString("fn"));
            c.setLastName(user.getString("ln"));
            c.setUsername(user.getString("un"));
            c.setPhone(user.getString("p"));
            String title = user.getString("t");
            if (title != null) {
                c.setGroup(true);
                c.setName(title);
            }
            PostBoxObject[] objs = user.getPostBoxObjectArray("ph");
            if (objs != null && objs.length > 0) {
                Set<PhotoData> photos = new HashSet<>();
                for (PostBoxObject o : objs) {
                    PostBoxObject r = o.getPostBoxObject("r");
                    if (r != null) {
                        long n1 = r.getLong("v");
                        int n2 = r.getInteger("l");
                        if (n1 != 0 && n2 != 0) {
                            Photo photo = new Photo();
                            photo.setName(n1 + "_" + n2);
                            photos.add(photo);
                        }
                        long p = r.getLong("p");
                        if (p != 0) {
                            Photo photo = new Photo();
                            photo.setName(String.valueOf(p));
                            photos.add(photo);
                        }
                    }
                }
                if (!photos.isEmpty()) {
                    c.setPhotos(new ArrayList<PhotoData>(photos));
                }
            }
        }
    }

    private PostBoxObject readPostBoxObject(boolean isRoot) {
        PostBoxObject obj = new PostBoxObject();
        int readLimit = data.length;
        if (!isRoot) {
            obj.hash = readInt32();
            int objLen = readInt32();
            readLimit = offset + objLen;
        }
        if (offset + 4 < readLimit && data[offset] == 0) {
            offset++;
            int objLen = readInt32();
            readLimit = offset + objLen;
        }
        while (offset < readLimit) {
            String key = readKeyString();
            if (key == null) {
                break;
            }
            int type = readNextByte() & 0xFF;
            Object val = null;
            int len = 0;
            switch (type) {
                case tInt32:
                    val = readInt32();
                    break;

                case tInt64:
                    val = readInt64();
                    break;

                case tBool:
                    val = readNextByte() != 0;
                    break;

                case tDouble:
                    // TODO: Check in real cases if it uses big or little endian.
                    long bits = readInt64();
                    val = Double.longBitsToDouble(bits);
                    break;

                case tString:
                    val = readString();
                    break;

                case tObject:
                    val = readPostBoxObject(false);
                    break;

                case tInt32Array:
                    len = readInt32();
                    int[] intArr = new int[len];
                    for (int i = 0; i < len; i++) {
                        intArr[i] = readInt32();
                    }
                    val = intArr;
                    break;

                case tInt64Array:
                    len = readInt32();
                    long[] lngArr = new long[len];
                    for (int i = 0; i < len; i++) {
                        lngArr[i] = readInt64();
                    }
                    val = lngArr;
                    break;

                case tObjectArray:
                    len = readInt32();
                    PostBoxObject[] objArr = new PostBoxObject[len];
                    for (int i = 0; i < len; i++) {
                        objArr[i] = readPostBoxObject(false);
                    }
                    val = objArr;
                    break;

                case tBytes:
                    len = readInt32();
                    byte[] bytes = new byte[len];
                    for (int i = 0; i < len; i++) {
                        bytes[i] = readNextByte();
                    }
                    val = bytes;
                    break;

                case tBytesArray:
                    len = readInt32();
                    byte[][] bytArr = new byte[len][];
                    for (int i = 0; i < len; i++) {
                        int arrLen = readInt32();
                        byte[] bi = bytArr[i] = new byte[arrLen];
                        for (int j = 0; j < arrLen; j++) {
                            bi[j] = readNextByte();
                        }
                    }
                    val = bytArr;
                    break;

                case tStringArray:
                    len = readInt32();
                    String[] strArr = new String[len];
                    for (int i = 0; i < len; i++) {
                        strArr[i] = readString();
                    }
                    val = strArr;
                    break;

                case tObjectDictionary:
                    len = readInt32();
                    Map<PostBoxObject, PostBoxObject> map = new HashMap<PostBoxObject, PostBoxObject>();
                    for (int i = 0; i < len; i++) {
                        PostBoxObject keyObj = readPostBoxObject(false);
                        PostBoxObject valObj = readPostBoxObject(false);
                        map.put(keyObj, valObj);
                    }
                    val = map;
                    break;

                case tNil:
                    break;

                default:
                    logger.warn("Unknown type while decoding PostBox {}", type);
                    break;
            }
            obj.fields.put(key, val);
        }
        return obj;
    }
}

class Photo implements PhotoData {
    private String name;
    private long size;

    public void setName(String name) {
        this.name = name;
    }

    public void setSize(long size) {
        this.size = size;
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public long getSize() {
        return size;
    }

    @Override
    public int hashCode() {
        return Objects.hash(name, size);
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj)
            return true;
        if (obj == null)
            return false;
        if (getClass() != obj.getClass())
            return false;
        Photo other = (Photo) obj;
        return Objects.equals(name, other.name) && size == other.size;
    }
}
