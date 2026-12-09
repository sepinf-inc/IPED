package iped.parsers.telegram;

import java.util.Date;

/**
 * A reaction to a message: either the reaction of a known contact or the remaining count of a reaction whose
 * authors are not stored in the message (e.g. in channels).
 */
public class Reaction {

    private final String emoji;
    private final long customEmojiId;
    private final boolean paid;
    private final int count;
    private final Contact from;
    private final Date date;
    private byte[] image;

    public Reaction(String emoji, long customEmojiId, boolean paid, int count, Contact from, Date date) {
        this.emoji = emoji;
        this.customEmojiId = customEmojiId;
        this.paid = paid;
        this.count = count;
        this.from = from;
        this.date = date;
    }

    /** Unicode emoji, or null for custom emoji and paid reactions. */
    public String getEmoji() {
        return emoji;
    }

    /** Document id of a custom emoji, or 0. */
    public long getCustomEmojiId() {
        return customEmojiId;
    }

    /** Paid (Telegram Stars) reaction. */
    public boolean isPaid() {
        return paid;
    }

    /** Number of reactions (or stars) this entry stands for. */
    public int getCount() {
        return count;
    }

    /** Who reacted, or null when unknown. */
    public Contact getFrom() {
        return from;
    }

    public Date getDate() {
        return date;
    }

    /** Image of a custom emoji, when its file was found. */
    public byte[] getImage() {
        return image;
    }

    public void setImage(byte[] image) {
        this.image = image;
    }
}
