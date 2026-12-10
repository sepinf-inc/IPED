package iped.parsers.standard;

import java.io.Serializable;

import org.apache.tika.parser.ParseContext;

/**
 * Options of {@link RawStringParser}, given to it in the {@link ParseContext}.
 * Immutable and serializable, so the same instance is shared by all the
 * contexts and is sent to the external parsing processes.
 */
public final class RawStringOptions implements Serializable {

    private static final long serialVersionUID = 1L;

    public static final int DEFAULT_MIN_STRING_SIZE = 4;

    /** Options used when the context has none. */
    public static final RawStringOptions DEFAULT = new RawStringOptions(DEFAULT_MIN_STRING_SIZE, false);

    private final int minStringSize;
    private final boolean allEncodings;

    /**
     * @param minStringSize
     *            minimum number of characters of the extracted strings
     * @param allEncodings
     *            true to also search UTF-8 and UTF-16 text in any script, false to
     *            search only Latin-1 text
     */
    public RawStringOptions(int minStringSize, boolean allEncodings) {
        this.minStringSize = minStringSize;
        this.allEncodings = allEncodings;
    }

    /**
     * @param minStringSize
     *            minimum number of characters of the extracted strings
     * @param encodings
     *            {@link RawStringParser#LATIN1} or {@link RawStringParser#ALL}, as
     *            in the configuration. Null means the default.
     */
    public RawStringOptions(int minStringSize, String encodings) {
        this(minStringSize, RawStringParser.ALL.equalsIgnoreCase(encodings));
    }

    /**
     * @return the options of the context, or {@link #DEFAULT} if it has none or
     *         if the context is null
     */
    public static RawStringOptions get(ParseContext context) {
        RawStringOptions options = context != null ? context.get(RawStringOptions.class) : null;
        return options != null ? options : DEFAULT;
    }

    public int getMinStringSize() {
        return minStringSize;
    }

    public boolean isAllEncodings() {
        return allEncodings;
    }

    @Override
    public boolean equals(Object obj) {
        if (!(obj instanceof RawStringOptions)) {
            return false;
        }
        RawStringOptions other = (RawStringOptions) obj;
        return minStringSize == other.minStringSize && allEncodings == other.allEncodings;
    }

    @Override
    public int hashCode() {
        return 31 * minStringSize + Boolean.hashCode(allEncodings);
    }

    @Override
    public String toString() {
        return "RawStringOptions[minStringSize=" + minStringSize + ", allEncodings=" + allEncodings + "]";
    }
}
