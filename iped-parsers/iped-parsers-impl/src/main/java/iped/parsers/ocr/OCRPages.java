package iped.parsers.ocr;

import java.io.Serializable;
import java.util.BitSet;

import org.apache.commons.codec.digest.DigestUtils;

/**
 * Pages of a PDF to be submitted to OCR, zero based. Set in the ParseContext by
 * the PDF parser when only some of the pages need OCR; without it, all the
 * pages are processed.
 */
public class OCRPages implements Serializable {

    private static final long serialVersionUID = 1L;

    private final BitSet pages;

    public OCRPages(BitSet pages) {
        this.pages = (BitSet) pages.clone();
    }

    public boolean contains(int page) {
        return pages.get(page);
    }

    public int count() {
        return pages.cardinality();
    }

    /**
     * Identifies the set of pages in the name of the stored OCR result, so the
     * text of some pages is not taken as the one of another set or of the whole
     * document.
     */
    public String getId() {
        return DigestUtils.md5Hex(pages.toByteArray());
    }

    @Override
    public String toString() {
        return pages.toString();
    }
}
