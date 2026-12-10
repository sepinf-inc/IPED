package iped.parsers.misc;

import java.io.Serializable;
import java.util.Objects;

import org.apache.tika.parser.ParseContext;

/**
 * Options of {@link PDFTextParser}, given to it in the {@link ParseContext}.
 * Immutable and serializable, so the same instance is shared by all the
 * contexts and is sent to the external parsing processes.
 */
public final class PDFTextOptions implements Serializable {

    private static final long serialVersionUID = 1L;

    public static final int DEFAULT_MAX_CHARS_TO_OCR = 100;

    /** Options used when the context has none. */
    public static final PDFTextOptions DEFAULT = new PDFTextOptions(false, false, DEFAULT_MAX_CHARS_TO_OCR);

    private final boolean sortChars;
    private final boolean processInlineImages;
    private final int maxCharsToOcr;

    /**
     * @param sortChars
     *            true to also extract the text sorted by its position in the pages
     * @param processInlineImages
     *            true to extract the images of the pages as subitems. It disables
     *            the OCR of the whole pages.
     * @param maxCharsToOcr
     *            maximum number of characters per page of a PDF to run OCR on its
     *            pages, when OCR is enabled
     */
    public PDFTextOptions(boolean sortChars, boolean processInlineImages, int maxCharsToOcr) {
        this.sortChars = sortChars;
        this.processInlineImages = processInlineImages;
        this.maxCharsToOcr = maxCharsToOcr;
    }

    /**
     * @return the options of the context, or {@link #DEFAULT} if it has none or
     *         if the context is null
     */
    public static PDFTextOptions get(ParseContext context) {
        PDFTextOptions options = context != null ? context.get(PDFTextOptions.class) : null;
        return options != null ? options : DEFAULT;
    }

    public boolean isSortChars() {
        return sortChars;
    }

    public boolean isProcessInlineImages() {
        return processInlineImages;
    }

    public int getMaxCharsToOcr() {
        return maxCharsToOcr;
    }

    @Override
    public boolean equals(Object obj) {
        if (!(obj instanceof PDFTextOptions)) {
            return false;
        }
        PDFTextOptions other = (PDFTextOptions) obj;
        return sortChars == other.sortChars && processInlineImages == other.processInlineImages
                && maxCharsToOcr == other.maxCharsToOcr;
    }

    @Override
    public int hashCode() {
        return Objects.hash(sortChars, processInlineImages, maxCharsToOcr);
    }

    @Override
    public String toString() {
        return "PDFTextOptions[sortChars=" + sortChars + ", processInlineImages=" + processInlineImages
                + ", maxCharsToOcr=" + maxCharsToOcr + "]";
    }
}
