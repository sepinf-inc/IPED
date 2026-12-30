package iped.parsers.misc;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;


import com.fasterxml.jackson.core.json.JsonReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;

import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.CompositeParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.Parser;
import org.apache.tika.parser.ParserDecorator;
import org.apache.tika.sax.BodyContentHandler;
import org.junit.Test;

import iped.content.TikaManager;
import iped.data.IItemReader;
import iped.parsers.ocr.OCRParser;
import iped.parsers.security.SignatureMetadata;
import iped.parsers.util.MetadataUtil;
import junit.framework.TestCase;

/**
 * Parses signed PDFs with the parser configuration distributed with IPED
 * (iped-app/resources/config/conf/ParserConfig.json), to check that PDFs still
 * reach PDFTextParser and that its signature parameters are applied.
 *
 * All Tika parsers are kept in the distributed order. Of the IPED parsers, only
 * the ones that declare application/pdf (OCRParser and PDFTextParser) are kept,
 * because others keep environment-dependent state in static fields. Entries
 * whose classes are not on this module's classpath are removed.
 */
public class PDFSignatureParserConfigTest extends TestCase {

    private static final File PARSER_CONFIG = new File("../../iped-app/resources/config/conf/ParserConfig.json");
    private static final String CORPUS = "test-files/pdf-signatures/pdf/";

    /** IPED parsers that declare application/pdf, in the distributed order OCRParser comes first */
    private static final Set<String> IPED_PDF_PARSERS = new HashSet<>(
            Arrays.asList("iped-tesseract-ocr-parser", "iped-pdf-text-parser"));

    private static final ObjectMapper MAPPER = JsonMapper.builder().enable(JsonReadFeature.ALLOW_JAVA_COMMENTS).build();

    /** the distributed ParserConfig.json without the IPED components that can not be created here */
    private static String loadableConfig(String json) throws Exception {
        JsonNode config = MAPPER.readTree(json);
        for (String section : new String[] { "parsers", "encoding-detectors" }) {
            for (Iterator<JsonNode> it = config.get(section).iterator(); it.hasNext();) {
                String name = it.next().fieldNames().next();
                // several IPED parsers keep tool paths or scripts found at first use in static
                // fields (e.g. RegRipperParser, PythonParser), which would break their own tests
                // when created here first, and others are not on the classpath of this module.
                // Only the IPED parsers that handle PDFs are kept.
                if (name.startsWith("iped-") && !IPED_PDF_PARSERS.contains(name)) {
                    it.remove();
                }
            }
        }
        return MAPPER.writeValueAsString(config);
    }

    private static Parser config(String json) throws Exception {
        return TikaManager.loadParsers(new ByteArrayInputStream(loadableConfig(json).getBytes(StandardCharsets.UTF_8)));
    }

    private static String distributedJson() throws Exception {
        assertTrue("not found: " + PARSER_CONFIG.getAbsolutePath(), PARSER_CONFIG.isFile());
        return new String(Files.readAllBytes(PARSER_CONFIG.toPath()), StandardCharsets.UTF_8);
    }

    private static Parser pdfParser(Parser config) {
        Parser parser = ((CompositeParser) config).getParsers().get(MediaType.application("pdf"));
        while (parser instanceof ParserDecorator) {
            parser = ((ParserDecorator) parser).getWrappedParser();
        }
        return parser;
    }

    /** parses a corpus file as an IPED item: ParsingTask sets name, length and IItemReader */
    private static Metadata parse(Parser config, String file, ParseContext context) throws Exception {
        File pdf = new File(Thread.currentThread().getContextClassLoader().getResource(CORPUS + file).toURI());
        Metadata metadata = new Metadata();
        metadata.set(HttpHeaders.CONTENT_TYPE, "application/pdf");
        metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, file);
        metadata.set(HttpHeaders.CONTENT_LENGTH, Long.toString(pdf.length()));
        context.set(IItemReader.class, (IItemReader) Proxy.newProxyInstance(IItemReader.class.getClassLoader(),
                new Class<?>[] { IItemReader.class }, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getName":
                            return file;
                        case "getLength":
                            return pdf.length();
                        case "getTempFile":
                            return pdf;
                        default:
                            throw new UnsupportedOperationException(method.getName());
                    }
                }));
        try (TikaInputStream in = TikaInputStream.get(Thread.currentThread().getContextClassLoader().getResourceAsStream(CORPUS + file))) {
            config.parse(in, new BodyContentHandler(-1), metadata, context);
        }
        MetadataUtil.normalizeMetadata(metadata);
        return metadata;
    }

    @Test
    public void testPdfsStillReachPDFTextParser() throws Exception {
        Parser config = config(distributedJson());
        assertEquals(PDFTextParser.class, pdfParser(config).getClass());
    }

    @Test
    public void testDistributedConfigExtractsSignatures() throws Exception {
        Parser config = config(distributedJson());
        List<Metadata> subitems = new ArrayList<>();
        ParseContext context = new ParseContext();
        context.set(Parser.class, new org.apache.tika.parser.AbstractParser() {
            private static final long serialVersionUID = 1L;

            @Override
            public java.util.Set<MediaType> getSupportedTypes(ParseContext c) {
                return java.util.Collections.singleton(PdfSignatureExtractor.PKCS7_SIGNATURE);
            }

            @Override
            public void parse(TikaInputStream stream, org.xml.sax.ContentHandler handler, Metadata md, ParseContext c) {
                subitems.add(md);
            }
        });

        Metadata metadata = parse(config, "C01_two_signatures.pdf", context);
        assertEquals("2", metadata.get(SignatureMetadata.COUNT));
        assertEquals("valid", metadata.get(SignatureMetadata.STATUS));
        assertEquals(2, metadata.getValues(SignatureMetadata.SIGNER_NAME).length);
        assertEquals("true", metadata.get("pdf:tk:has-signature"));
        assertEquals(2, subitems.size());
        assertEquals("Signature1.p7s", subitems.get(0).get(TikaCoreProperties.RESOURCE_NAME_KEY));
    }

    @Test
    public void testParametersAreApplied() throws Exception {
        String json = distributedJson();
        String noFiles = json.replace("\"extractSignatureFiles\": true", "\"extractSignatureFiles\": false");
        assertFalse("extractSignatureFiles not found in ParserConfig.json", noFiles.equals(json));
        String off = json.replace("\"extractSignatures\": true", "\"extractSignatures\": false");
        assertFalse("extractSignatures not found in ParserConfig.json", off.equals(json));

        List<Metadata> subitems = new ArrayList<>();
        ParseContext context = new ParseContext();
        context.set(Parser.class, new org.apache.tika.parser.AbstractParser() {
            private static final long serialVersionUID = 1L;

            @Override
            public java.util.Set<MediaType> getSupportedTypes(ParseContext c) {
                return java.util.Collections.singleton(PdfSignatureExtractor.PKCS7_SIGNATURE);
            }

            @Override
            public void parse(TikaInputStream stream, org.xml.sax.ContentHandler handler, Metadata md, ParseContext c) {
                subitems.add(md);
            }
        });
        Metadata withoutFiles = parse(config(noFiles), "A01_pades_bb_single.pdf", context);
        assertEquals("1", withoutFiles.get(SignatureMetadata.COUNT));
        assertTrue(subitems.isEmpty());

        Metadata disabled = parse(config(off), "A01_pades_bb_single.pdf", new ParseContext());
        assertNull(disabled.get(SignatureMetadata.COUNT));
        // Tika still flags the document
        assertEquals("true", disabled.get("pdf:tk:has-signature"));
    }
}
