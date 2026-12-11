/*
 * Copyright 2012-2014, Luis Filipe da Cruz Nassif
 * 
 * This file is part of Indexador e Processador de Evidências Digitais (IPED).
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
package iped.parsers.misc;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.BitSet;
import java.util.Base64;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.io.MemoryUsageSetting;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.tika.annotation.TikaComponent;
import org.apache.tika.exception.TikaException;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.extractor.EmbeddedDocumentUtil;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.Office;
import org.apache.tika.metadata.PDF;
import org.apache.tika.metadata.Property;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.pdf.PDFParser;
import org.apache.tika.parser.pdf.PDFParserConfig;
import org.icepdf.core.pobjects.Document;
import org.icepdf.core.pobjects.PDate;
import org.icepdf.core.pobjects.PInfo;
import org.icepdf.core.pobjects.graphics.text.PageText;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import iped.data.IItemReader;
import iped.exception.ZipBombException;
import iped.parsers.fork.EmbeddedDocumentParser;
import iped.parsers.misc.PdfSignatureExtractor.SignatureInfo;
import iped.parsers.ocr.OCRPages;
import iped.parsers.ocr.OCRParser;
import iped.parsers.security.SignatureMetadata;
import iped.parsers.util.CharCountContentHandler;
import iped.parsers.util.ComputeThumb;
import iped.parsers.util.EmbeddedDocuments;
import iped.parsers.util.ItemInfo;
import iped.parsers.util.PDFToThumb;
import iped.properties.ExtraProperties;

/**
 * Parser para arquivos PDF. Chama o parser OCR caso habilitado se o PDF tiver
 * pouco texto, provavelmente por conter imagens digitalizadas. Também permite
 * processar o PDF com e sem ordenação dos caracteres ao mesmo tempo.
 * 
 * @author Nassif
 *
 */
@TikaComponent(name = "iped-pdf-text-parser", spi = false)
public class PDFTextParser extends PDFParser {

    private static Logger LOGGER = LoggerFactory.getLogger(PDFTextParser.class);

    private static AtomicBoolean checked = new AtomicBoolean();

    public static final String MAX_CHARS_TO_OCR = "pdfparser.maxCharsToOcr";
    public static final String MAX_UNMAPPED_CHARS_TO_OCR = "pdfparser.maxUnmappedCharsToOcr";
    public static final String SORT_PDF_CHARS = "pdfparser.sortPdfChars"; //$NON-NLS-1$
    public static final String PROCESS_INLINE_IMAGES = "pdfparser.processInlineImages"; //$NON-NLS-1$
    public static final String CREATE_THUMB = "pdfparser.createThumb"; //$NON-NLS-1$
    public static final String THUMB_SIZE = "pdfparser.thumbSize"; //$NON-NLS-1$

    private int maxCharsToOcr = Integer.valueOf(System.getProperty(MAX_CHARS_TO_OCR, "100"));
    private float maxUnmappedCharsToOcr = Float.parseFloat(System.getProperty(MAX_UNMAPPED_CHARS_TO_OCR, "10"));
    private boolean sortPDFChars = Boolean.valueOf(System.getProperty(SORT_PDF_CHARS, "false")); //$NON-NLS-1$
    private boolean processEmbeddedImages = Boolean.valueOf(System.getProperty(PROCESS_INLINE_IMAGES, "false")); //$NON-NLS-1$

    private boolean useIcePDFParsing = false;
    private boolean extractSignatures = true;
    private boolean extractSignatureFiles = true;
    private int maxMainMemoryBytes = 100000000;

    static {
        SignatureMetadata.init();
    }

    private static final long serialVersionUID = 1L;

    public static final MediaType PDF_TYPE = MediaType.application("pdf"); //$NON-NLS-1$

    private static final Set<MediaType> SUPPORTED_TYPES = Collections.singleton(PDF_TYPE);
    private PDFParser PDFParser;
    private PDFParserConfig sortedConfig = new PDFParserConfig();
    private OCRParser ocrParser = new OCRParser();
    private PDFParserConfig defaultConfig = new PDFParserConfig();

    public PDFTextParser() {
        if (PDFParser == null) {
            PDFParser = new PDFParser();
            sortedConfig.setSortByPosition(true);
        }
        if (!checked.getAndSet(true)) {
            Iterator<ImageReader> readers = ImageIO.getImageReadersBySuffix("jp2"); //$NON-NLS-1$
            ImageReader reader = null;
            while (readers.hasNext()) {
                reader = readers.next();
                if (reader != null && reader.canReadRaster())
                    break;
                else
                    reader = null;
            }
            if (reader == null) {
                String msg = "Plugin JPEG2000 not found, JPX images will not be decoded from PDFs."
                        + " You can download it from https://mvnrepository.com/artifact/com.github.jai-imageio/jai-imageio-jpeg2000/1.4.0"
                        + " and put it in plugins folder. Warn: that plugin is worse to decode JPX outside of PDFs!";
                // Are we in analysis app?
                if (System.getProperty("iped.javaVersionChecked") != null) {
                    LOGGER.info(msg);
                } else {
                    LOGGER.warn(msg);
                }
            }
        }
    }

    public void setUseIcePDF(boolean value) {
        this.useIcePDFParsing = value;
    }

    /**
     * Extracts digital signature metadata, see {@link PdfSignatureExtractor}.
     */
    public void setExtractSignatures(boolean value) {
        this.extractSignatures = value;
    }

    /**
     * When extracting signatures, also extracts each signature as a .p7s subitem
     * with its own fields. Only takes effect when PDFs are expanded (PDF Documents
     * in CategoriesToExpand.txt), since otherwise IPED would parse the subitems
     * into the PDF text.
     */
    public void setExtractSignatureFiles(boolean value) {
        this.extractSignatureFiles = value;
    }

    @Override
    public Set<MediaType> getSupportedTypes(ParseContext arg0) {
        return SUPPORTED_TYPES;
    }
    

    @Override
    public void parse(TikaInputStream stream, ContentHandler handler, Metadata metadata, ParseContext context)
            throws IOException, SAXException, TikaException {

        metadata.set(HttpHeaders.CONTENT_TYPE, "application/pdf"); //$NON-NLS-1$
        
        ItemInfo itemInfo = context.get(ItemInfo.class);

        handler.startDocument();
        CharCountContentHandler countHandler = new CharCountContentHandler(handler);

        try {
            TikaInputStream tis = stream;

            File file = null;
            Exception exception = null;
            boolean createThumb = Boolean.valueOf(System.getProperty(CREATE_THUMB)) && context.get(ComputeThumb.class) != null;
            // Signature verification reads the signed byte ranges from a file. When the
            // stream has no file but the IItemReader in the context is this PDF, the file is
            // only requested later, for the PDFs that turn out to be signed. Decided before
            // parsing, while the metadata is still the one the caller passed.
            IItemReader item = contextItem(context, metadata);
            boolean signatureFileLater = extractSignatures && !tis.hasFile() && item != null;
            if (ocrParser.isEnabled() || createThumb || (extractSignatures && !signatureFileLater))
                file = tis.getFile();

            int numPages = 0;

            if (useIcePDFParsing) {
                numPages = icePDFParse(tis, countHandler, metadata);

            } else {
                if (sortPDFChars) {
                    file = tis.getFile();
                    // since Tika 4 the parser takes the whole configuration of the context
                    PDFParserConfig previousConfig = context.get(PDFParserConfig.class);
                    context.set(PDFParserConfig.class, sortedConfig);
                    try {
                        PDFParser.parse(tis, countHandler, new Metadata(), context);

                    } catch (Exception e) {
                        exception = e;
                    } finally {
                        context.set(PDFParserConfig.class, previousConfig);
                        tis = TikaInputStream.get(file.toPath());
                    }
                }

                PDFParserConfig config = context.get(PDFParserConfig.class, defaultConfig);
                config.setExtractInlineImages(processEmbeddedImages);
                config.setCatchIntermediateIOExceptions(true);
                config.setExtractActions(true);
                config.setExtractAnnotationText(true);
                config.setExtractBookmarksText(true);
                config.setMaxMainMemoryBytes(maxMainMemoryBytes);
                config.setDetectAngles(true);
                context.set(PDFParserConfig.class, config);

                try {
                    PDFParser.parse(tis, countHandler, metadata, context);

                } catch (Exception e) {
                    if (exception == null)
                        exception = e;
                } finally {
                    if (sortPDFChars)
                        tis.close();
                }

                if (metadata.get("xmpTPg:NPages") != null) //$NON-NLS-1$
                    numPages = Integer.parseInt(metadata.get("xmpTPg:NPages")); //$NON-NLS-1$
            }

            if (numPages == 0)
                if (metadata.get(TikaCoreProperties.RESOURCE_NAME_KEY).startsWith("Carved")) //$NON-NLS-1$
                    throw new TikaException("PDF document contains zero pages"); //$NON-NLS-1$
                else
                    numPages = 1;

            if (extractSignatures) {
                // With catchIntermediateIOExceptions, an error while walking the AcroForm is
                // only recorded as a warning, so its signature fields may not have been seen.
                // Signatures live in AcroForm fields, which Tika reports separately.
                boolean acroFormWarning = metadata.getValues(TikaCoreProperties.TIKA_META_EXCEPTION_WARNING).length > 0
                        && Boolean.parseBoolean(metadata.get(PDF.HAS_ACROFORM_FIELDS));
                boolean tikaMayHaveMissed = useIcePDFParsing || exception != null || acroFormWarning;
                extractSignatures(file, item, metadata, tikaMayHaveMissed, handler, context);
            }

            int charCount = countHandler.getCharCount();
            metadata.set(Office.CHARACTER_COUNT, charCount);

            if (ocrParser.isEnabled() && !processEmbeddedImages) {
                BitSet pages = getPagesToOcr(metadata, numPages, maxCharsToOcr, maxUnmappedCharsToOcr);
                boolean ocr;
                OCRPages subset = null;
                if (pages == null) {
                    // no counters per page: decided by the average of the document
                    ocr = charCount / numPages <= maxCharsToOcr;
                } else {
                    ocr = !pages.isEmpty();
                    if (pages.cardinality() < numPages) {
                        subset = new OCRPages(pages);
                    }
                }
                if (ocr) {
                    LOGGER.debug("OCR of {} of {} pages of '{}'", subset == null ? numPages : subset.count(), numPages,
                            itemInfo != null ? itemInfo.getPath() : null);
                    tis = TikaInputStream.get(file.toPath());
                    context.set(OCRPages.class, subset);
                    try {
                        ocrParser.parse(tis, countHandler, metadata, context);

                    } catch (Exception e) {
                        LOGGER.warn("OCRParser error on '{}' ({} bytes)\t{}", itemInfo != null ? itemInfo.getPath() : null, file.length(), e.toString());
                        LOGGER.debug("", e);
                    } finally {
                        context.set(OCRPages.class, null);
                        tis.close();
                    }
                }
            }
            
            if (createThumb) {
                byte[] thumb = null;
                try (PDFToThumb pdfToThumb = new PDFToThumb()) {
                    int thumbSize = Integer.valueOf(System.getProperty(THUMB_SIZE));
                    BufferedImage img = pdfToThumb.getPdfThumb(file, thumbSize);
                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    if (img != null) {
                        ImageIO.write(img, "jpg", baos);
                    }
                    thumb = baos.toByteArray();
                } catch (Throwable t) {
                    thumb = new byte[0];
                    LOGGER.warn("PDF thumb error on '{}' ({} bytes)\t{}", itemInfo != null ? itemInfo.getPath() : null, file.length(), t.toString());
                    LOGGER.debug("", t);
                } finally {
                    metadata.set(ExtraProperties.THUMBNAIL_BASE64, Base64.getEncoder().encodeToString(thumb));
                }
            }

            if (exception instanceof IOException) {
                throw (IOException) exception;
            } else if (exception instanceof TikaException) {
                throw (TikaException) exception;
            } else if (exception instanceof SAXException) {
                throw (SAXException) exception;
            } else if (exception instanceof RuntimeException) {
                throw (RuntimeException) exception;
            }

        } finally {
            handler.endDocument();
        }

    }

    /**
     * Selects the pages to submit to OCR with the counters Tika writes for each
     * page, by the rule of its AUTO strategy: pages with few characters, or with
     * many characters without unicode mapping, whose text is usually garbage.
     * 
     * @param maxUnmappedChars
     *            a value below 1 is a fraction of the characters of the page
     * @return the zero based pages, or null if the counters are not available for
     *         all the pages (e.g. parsing error or another PDF library)
     */
    static BitSet getPagesToOcr(Metadata metadata, int numPages, int maxChars, float maxUnmappedChars) {
        String[] chars = metadata.getValues(PDF.CHARACTERS_PER_PAGE);
        String[] unmapped = metadata.getValues(PDF.UNMAPPED_UNICODE_CHARS_PER_PAGE);
        if (chars.length == 0 || chars.length != numPages || unmapped.length != numPages) {
            return null;
        }
        BitSet pages = new BitSet(numPages);
        try {
            for (int page = 0; page < numPages; page++) {
                int total = Integer.parseInt(chars[page]);
                int notMapped = Integer.parseInt(unmapped[page]);
                boolean garbage = maxUnmappedChars < 1 ? (float) notMapped / total > maxUnmappedChars
                        : notMapped > maxUnmappedChars;
                if (total <= maxChars || garbage) {
                    pages.set(page);
                }
            }
        } catch (NumberFormatException e) {
            return null;
        }
        return pages;
    }

    private static final Property[] TIKA_SIGNATURE_PROPERTIES = { TikaCoreProperties.SIGNATURE_NAME,
            TikaCoreProperties.SIGNATURE_DATE, TikaCoreProperties.SIGNATURE_LOCATION, TikaCoreProperties.SIGNATURE_REASON,
            TikaCoreProperties.SIGNATURE_FILTER, TikaCoreProperties.SIGNATURE_CONTACT_INFO };

    /**
     * Adds signature metadata. Runs on documents Tika flagged as signed and on the
     * other documents with a /ByteRange entry, so unsigned PDFs are not loaded
     * again. Tika only sees the signatures listed in the AcroForm, and not even
     * those of XFA forms: a document rewritten after signing may keep its
     * signatures out of the AcroForm. Errors are logged and never stop the parsing
     * of the PDF.
     */
    private void extractSignatures(File file, IItemReader item, Metadata metadata, boolean tikaMayHaveMissed,
            ContentHandler handler, ParseContext context) throws ZipBombException {
        ItemInfo itemInfo = context.get(ItemInfo.class);
        File pdf = file;
        try {
            boolean flagged = Boolean.parseBoolean(metadata.get(TikaCoreProperties.HAS_SIGNATURE));
            // Tika writes these keys since version 2.5, only for the signatures listed in
            // the AcroForm: the values of all signatures are added below
            for (Property property : TIKA_SIGNATURE_PROPERTIES) {
                metadata.remove(property.getName());
            }
            boolean xfa = Boolean.parseBoolean(metadata.get(PDF.HAS_XFA));
            // Signers write /ByteRange uncompressed, to fill it in after signing. A later
            // compressed rewrite could hide it, so when Tika may have missed signatures no
            // count is written if it is not found.
            if (!flagged) {
                boolean found;
                if (pdf != null) {
                    found = PdfSignatureExtractor.mayContainSignature(pdf);
                } else {
                    // no file only when the context item is this PDF (signatureFileLater):
                    // scan its stream, the temp file is only needed if /ByteRange is there
                    try (InputStream in = item.getBufferedInputStream()) {
                        found = PdfSignatureExtractor.mayContainSignature(in);
                    }
                }
                if (!found) {
                    if (!xfa && !tikaMayHaveMissed) {
                        metadata.set(SignatureMetadata.COUNT, "0");
                    }
                    return;
                }
            }
            if (pdf == null) {
                pdf = item.getTempFile();
                if (pdf == null) {
                    LOGGER.warn("No file to read the digital signatures of '{}'", //$NON-NLS-1$
                            itemInfo != null ? itemInfo.getPath() : null);
                    return;
                }
            }
            List<SignatureInfo> signatures;
            try (PDDocument document = Loader.loadPDF(pdf, MemoryUsageSetting.setupMixed(maxMainMemoryBytes).streamCache)) {
                signatures = new PdfSignatureExtractor().extract(document, pdf);
            }
            PdfSignatureExtractor.addMetadata(signatures, metadata);
            // after closing the document: extracting subitems may wait on IPED's queue
            // Subitems only for a PDF that is itself an item: a PDF parsed inline, inside a
            // container that is not expanded, has its children parsed into its text.
            if (extractSignatureFiles && item != null) {
                extractSignatureFiles(signatures, handler, context);
            }
        } catch (ZipBombException e) {
            // thrown by IPED when extracting the .p7s subitems to abort the parent parse
            throw e;
        } catch (InvalidPasswordException e) {
            // encrypted with a user password: already reported by the PDF parsing
            LOGGER.debug("Encrypted PDF, signatures not extracted", e);
        } catch (Exception | StackOverflowError e) {
            // StackOverflowError: deeply nested ASN.1 in /Contents, it must not skip OCR and thumbnail
            String path = itemInfo != null ? itemInfo.getPath() : null;
            LOGGER.warn("Error extracting PDF signatures from '{}' ({} bytes)\t{}", path, //$NON-NLS-1$
                    pdf != null ? pdf.length() : null, e.toString());
            LOGGER.debug("", e);
        }
    }

    /**
     * The IItemReader IPED puts in the context, if it is the PDF being parsed, or
     * null. Documents parsed inline share their parent's context, so both name and
     * length must match (ParsingTask sets both in the item metadata).
     */
    private static IItemReader contextItem(ParseContext context, Metadata metadata) {
        IItemReader item = context.get(IItemReader.class);
        if (item == null || item.getLength() == null) {
            return null;
        }
        String name = metadata.get(TikaCoreProperties.RESOURCE_NAME_KEY);
        String length = metadata.get(HttpHeaders.CONTENT_LENGTH);
        boolean same = name != null && name.equals(item.getName()) && length != null
                && length.equals(item.getLength().toString());
        return same ? item : null;
    }

    private void extractSignatureFiles(List<SignatureInfo> signatures, ContentHandler handler, ParseContext context)
            throws IOException, SAXException {
        EmbeddedDocumentExtractor extractor = EmbeddedDocumentUtil.getEmbeddedDocumentExtractor(context);
        // When PDFs are not expanded (the default CategoriesToExpand), IPED parses
        // embedded documents into the parent text instead of creating subitems: that
        // would add raw CMS strings to the text of every signed PDF. The signature
        // fields are already on the PDF item, so the files are only extracted when they
        // become subitems.
        if (extractor instanceof EmbeddedDocumentParser) {
            return;
        }
        for (SignatureInfo info : signatures) {
            // A signature without a value (reserved and never filled, or removed) becomes
            // an empty file: the subitem is where the details of each signature are, so
            // there is one for every signature counted on the PDF item.
            byte[] cms = PdfSignatureExtractor.cmsBytes(info);
            Metadata subitemMetadata = PdfSignatureExtractor.subitemMetadata(info);
            if (extractor.shouldParseEmbedded(subitemMetadata, context)) {
                try (InputStream in = new ByteArrayInputStream(cms)) {
                    EmbeddedDocuments.parseEmbedded(extractor, in, handler, subitemMetadata, context, false);
                }
            }
        }
    }

    /*
     * Parsing alternativo utilizando outra biblioteca (IcePDF)
     */
    private int icePDFParse(TikaInputStream tis, ContentHandler handler, Metadata metadata) throws TikaException {

        Document iceDoc = null;
        try {
            iceDoc = new Document();
            iceDoc.setFile(tis.getFile().getAbsolutePath());

            int numPages = iceDoc.getNumberOfPages();
            for (int i = 0; i < numPages; i++) {
                try {
                    PageText pageText = iceDoc.getPageText(i);
                    if (pageText != null) {
                        char[] chars = ("\nPage " + i + "\n").toCharArray(); //$NON-NLS-1$ //$NON-NLS-2$
                        handler.characters(chars, 0, chars.length);
                        chars = pageText.toString().toCharArray();
                        handler.characters(chars, 0, chars.length);
                    }
                } catch (Exception e) {
                    e.printStackTrace();
                }
            }

            try {
                PInfo info = iceDoc.getInfo();
                String value = info.getSubject();
                if (value != null)
                    metadata.add(TikaCoreProperties.SUBJECT, value);
                value = info.getTitle();
                if (value != null)
                    metadata.add(TikaCoreProperties.TITLE, value);
                value = info.getAuthor();
                if (value != null)
                    metadata.add(TikaCoreProperties.CREATOR, value);
                value = info.getCreator();
                if (value != null)
                    metadata.add(TikaCoreProperties.CREATOR, value);
                value = info.getProducer();
                if (value != null)
                    metadata.add(TikaCoreProperties.CREATOR_TOOL, value);
                value = info.getKeywords();
                if (value != null)
                    metadata.add(Office.KEYWORDS, value);
                PDate date = info.getCreationDate();
                if (date != null)
                    metadata.add(TikaCoreProperties.CREATED, date.toString());
                date = info.getModDate();
                if (date != null)
                    metadata.add(TikaCoreProperties.MODIFIED, date.toString());

            } catch (Exception e) {
                e.printStackTrace();
            }

            return numPages;

        } catch (Exception e) {
            e.printStackTrace();
            throw new TikaException("IcePDF Exception", e); //$NON-NLS-1$

        } finally {
            if (iceDoc != null)
                iceDoc.dispose();
        }

    }

}
