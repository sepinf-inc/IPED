package iped.parsers.security;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.TimeZone;

import org.apache.tika.detect.Detector;
import org.apache.tika.exception.TikaException;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.BodyContentHandler;
import org.bouncycastle.asn1.ASN1EncodableVector;
import org.bouncycastle.asn1.ASN1Integer;
import org.bouncycastle.asn1.ASN1Primitive;
import org.bouncycastle.asn1.DEROctetString;
import org.bouncycastle.asn1.DERSequence;
import org.bouncycastle.asn1.DERSet;
import org.bouncycastle.asn1.DERTaggedObject;
import org.bouncycastle.asn1.cms.CMSObjectIdentifiers;
import org.bouncycastle.asn1.cms.ContentInfo;
import org.bouncycastle.asn1.nist.NISTObjectIdentifiers;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.AlgorithmIdentifier;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.cert.X509v2CRLBuilder;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.Test;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import iped.parsers.security.detector.ASN1SequenceDetector;
import iped.parsers.security.detector.PemDetector;
import iped.parsers.standard.StandardParser;
import iped.parsers.util.Messages;
import junit.framework.TestCase;

public class CryptoObjectParserTest extends TestCase {

    private static InputStream getStream(String name) {
        return Thread.currentThread().getContextClassLoader().getResourceAsStream(name);
    }

    @Test
    public void testCertificateParsingDER() throws IOException, SAXException, TikaException {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        CryptoObjectParser parser = new CryptoObjectParser();
        Metadata metadata = new Metadata();
        metadata.add(StandardParser.INDEXER_CONTENT_TYPE, ASN1SequenceUtils.ASN1_SEQUENCE_MIME.toString());
        ContentHandler handler = new BodyContentHandler();
        ParseContext context = new ParseContext();
        parser.getSupportedTypes(context);
        try (InputStream stream = getStream("test-files/test_serverCert.der")) {

            parser.parse(stream, handler, metadata, context);
            String hts = handler.toString();

            assertTrue(hts.contains(Messages.getString("CryptoObjectParser.Cert.Subject")));
            assertTrue(hts.contains(
                    "C=BR,ST=Brasília,L=Asa Sul,O=Polícia Federal,OU=PF,CN=pf.gov.br,E=guilhermeandreuce@gmail.com"));
            assertTrue(hts.contains(Messages.getString("CryptoObjectParser.Cert.SerialNumber")));
            assertTrue(hts.contains("12677675471164634689"));
            assertTrue(hts.contains(Messages.getString("CryptoObjectParser.Cert.SignatureAlgorithm")));
            assertTrue(hts.contains("SHA1WITHRSA"));
            assertTrue(hts.contains(Messages.getString("CryptoObjectParser.Cert.Issuer")));
            assertTrue(hts.contains(Messages.getString("CryptoObjectParser.Cert.ValidFrom")));
            assertTrue(hts.contains("Jun 01 17:28:38 UTC 2021"));
            assertTrue(hts.contains("Jul 01 17:28:38 UTC 2021"));
            assertTrue(hts.contains(Messages.getString("CryptoObjectParser.Cert.AlternativeNames")));
            assertTrue(hts.contains(Messages.getString("CryptoObjectParser.Cert.NoAlternativeNamesFound")));

            assertEquals("12677675471164634689", metadata.get("crypto:certificate:serialNumber"));
            assertEquals("2021-06-01T17:28:38Z", metadata.get("crypto:certificate:notBefore"));
            assertEquals("2021-07-01T17:28:38Z", metadata.get("crypto:certificate:notAfter"));
            assertEquals("C=BR,ST=Brasília,L=Asa Sul,O=Polícia Federal,OU=PF,CN=pf.gov.br,E=guilhermeandreuce@gmail.com", metadata.get("crypto:certificate:subject"));
            assertEquals("C=BR,ST=Brasília,L=Asa Sul,O=Polícia Federal,OU=PF,CN=pf.gov.br,E=guilhermeandreuce@gmail.com", metadata.get("crypto:certificate:issuer"));
        }
    }

    @Test
    public void testCertificateParsingPEM() throws IOException, SAXException, TikaException {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        CryptoObjectParser parser = new CryptoObjectParser();
        Metadata metadata = new Metadata();
        metadata.add(StandardParser.INDEXER_CONTENT_TYPE, CryptoObjectMimeTypes.X509_CERT_TYPE.toString());
        ContentHandler handler = new BodyContentHandler();
        ParseContext context = new ParseContext();
        parser.getSupportedTypes(context);
        try (InputStream stream = getStream("test-files/test_serverPEM.pem")) {
            parser.parse(stream, handler, metadata, context);
            String hts = handler.toString();

            assertTrue(hts.contains(Messages.getString("CryptoObjectParser.Cert.Subject")));
            assertTrue(hts.contains(
                    "C=BR,ST=Brasília,L=Asa Sul,O=Polícia Federal,OU=PF,CN=pf.gov.br,E=guilhermeandreuce@gmail.com"));
            assertTrue(hts.contains(Messages.getString("CryptoObjectParser.Cert.SerialNumber")));
            assertTrue(hts.contains("12677675471164634689"));
            assertTrue(hts.contains(Messages.getString("CryptoObjectParser.Cert.SignatureAlgorithm")));
            assertTrue(hts.contains("SHA1WITHRSA"));
            assertTrue(hts.contains(Messages.getString("CryptoObjectParser.Cert.Issuer")));
            assertTrue(hts.contains(Messages.getString("CryptoObjectParser.Cert.ValidFrom")));
            assertTrue(hts.contains("Jun 01 17:28:38 UTC 2021"));
            assertTrue(hts.contains("Jul 01 17:28:38 UTC 2021"));
            assertTrue(hts.contains(Messages.getString("CryptoObjectParser.Cert.AlternativeNames")));
            assertTrue(hts.contains(Messages.getString("CryptoObjectParser.Cert.NoAlternativeNamesFound")));

            assertEquals("12677675471164634689", metadata.get("crypto:certificate:serialNumber"));
            assertEquals("2021-06-01T17:28:38Z", metadata.get("crypto:certificate:notBefore"));
            assertEquals("2021-07-01T17:28:38Z", metadata.get("crypto:certificate:notAfter"));
            assertEquals("C=BR,ST=Brasília,L=Asa Sul,O=Polícia Federal,OU=PF,CN=pf.gov.br,E=guilhermeandreuce@gmail.com", metadata.get("crypto:certificate:subject"));
            assertEquals("C=BR,ST=Brasília,L=Asa Sul,O=Polícia Federal,OU=PF,CN=pf.gov.br,E=guilhermeandreuce@gmail.com", metadata.get("crypto:certificate:issuer"));
        }
    }

    @Test
    public void testCertificateParsingPKCS7() throws IOException, SAXException, TikaException {

        CryptoObjectParser parser = new CryptoObjectParser();
        Metadata metadata = new Metadata();
        metadata.add(StandardParser.INDEXER_CONTENT_TYPE, CryptoObjectMimeTypes.PKCS7_SIGNED_DATA_TYPE.toString());
        ContentHandler handler = new BodyContentHandler();
        ParseContext context = new ParseContext();
        parser.getSupportedTypes(context);

        List<Exception> exceptions = new ArrayList<>();
        List<X509CertificateHolder> certificates = new ArrayList<>();

        context.set(EmbeddedDocumentExtractor.class, new EmbeddedDocumentExtractor() {
            @Override
            public boolean shouldParseEmbedded(Metadata arg0) {
                return true;
            }

            @Override
            public void parseEmbedded(InputStream stream, ContentHandler arg1, Metadata metadata, boolean arg3)
                    throws SAXException, IOException {
                try {
                    CertificateFactory cf = CertificateFactory.getInstance("X.509", new BouncyCastleProvider());
                    X509Certificate cert = (X509Certificate) cf.generateCertificate(stream);
                    certificates.add(new X509CertificateHolder(cert.getEncoded()));
                } catch (Exception e) {
                    exceptions.add(e);
                } finally {
                }
            }
        });

        try (InputStream stream = getStream("test-files/test_serverPKCS7.p7b")) {
            parser.parse(stream, handler, metadata, context);
            
            assertEquals(0, exceptions.size());
            assertEquals(1, certificates.size());
            assertEquals("C=BR,ST=Brasília,L=Asa Sul,O=Polícia Federal,OU=PF,CN=pf.gov.br,E=guilhermeandreuce@gmail.com", certificates.get(0).getSubject().toString());

        }

    }

    private static List<byte[]> parseCollectingEmbedded(byte[] data, Metadata metadata, ContentHandler handler)
            throws IOException, SAXException, TikaException {

        List<byte[]> embedded = new ArrayList<>();
        ParseContext context = new ParseContext();
        context.set(EmbeddedDocumentExtractor.class, new EmbeddedDocumentExtractor() {
            @Override
            public boolean shouldParseEmbedded(Metadata metadata) {
                return true;
            }

            @Override
            public void parseEmbedded(InputStream stream, ContentHandler handler, Metadata metadata, boolean outputHtml)
                    throws SAXException, IOException {
                embedded.add(stream.readAllBytes());
            }
        });
        new CryptoObjectParser().parse(new ByteArrayInputStream(data), handler, metadata, context);
        return embedded;
    }

    @Test
    public void testCRLWithoutNextUpdate() throws Exception {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));

        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair keyPair = generator.generateKeyPair();

        // nextUpdate is optional and is not set here
        X509v2CRLBuilder builder = new X509v2CRLBuilder(new X500Name("CN=Test CA"), new Date(1622568518000L));
        byte[] crl = builder.build(new JcaContentSignerBuilder("SHA256withRSA").build(keyPair.getPrivate())).getEncoded();

        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        parseCollectingEmbedded(crl, metadata, handler);

        assertEquals("X509CRL", metadata.get("crypto:object:class"));
        assertEquals("CN=Test CA", metadata.get("crypto:crl:issuer"));
        assertEquals("2021-06-01T17:28:38Z", metadata.get("crypto:crl:thisUpdate"));
        assertNull(metadata.get("crypto:crl:nextUpdate"));
        assertTrue(handler.toString().contains(Messages.getString("CryptoObjectParser.NotDefined")));
    }

    @Test
    public void testSignedAndEnvelopedData() throws Exception {

        byte[] certBytes;
        try (InputStream stream = getStream("test-files/test_serverCert.der")) {
            certBytes = stream.readAllBytes();
        }

        ASN1EncodableVector encryptedContentInfo = new ASN1EncodableVector();
        encryptedContentInfo.add(CMSObjectIdentifiers.data);
        encryptedContentInfo.add(new AlgorithmIdentifier(NISTObjectIdentifiers.id_aes128_CBC, new DEROctetString(new byte[16])));

        ASN1EncodableVector signedAndEnvelopedData = new ASN1EncodableVector();
        signedAndEnvelopedData.add(new ASN1Integer(1));
        signedAndEnvelopedData.add(new DERSet()); // recipientInfos
        signedAndEnvelopedData.add(new DERSet()); // digestAlgorithms
        signedAndEnvelopedData.add(new DERSequence(encryptedContentInfo));
        signedAndEnvelopedData.add(new DERTaggedObject(false, 0, new DERSet(ASN1Primitive.fromByteArray(certBytes)))); // certificates
        signedAndEnvelopedData.add(new DERSet()); // signerInfos

        byte[] data = new ContentInfo(CMSObjectIdentifiers.signedAndEnvelopedData, new DERSequence(signedAndEnvelopedData)).getEncoded();

        Metadata metadata = new Metadata();
        List<byte[]> embedded = parseCollectingEmbedded(data, metadata, new BodyContentHandler());

        assertEquals("ContentInfo", metadata.get("crypto:object:class"));
        assertEquals("signedAndEnvelopedData", metadata.get("crypto:cms:contentType"));
        assertEquals(1, embedded.size());
        assertTrue(Arrays.equals(certBytes, embedded.get(0)));
    }

    @Test
    public void testUnknownPemObject() throws Exception {

        String pem = "-----BEGIN UNKNOWN OBJECT-----\nAQIDBAUGBwg=\n-----END UNKNOWN OBJECT-----\n";

        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        parseCollectingEmbedded(pem.getBytes(StandardCharsets.US_ASCII), metadata, handler);

        assertEquals("Unknown", metadata.get("crypto:object:class"));
        assertTrue(handler.toString().contains(Messages.getString("CryptoObjectParser.UnknownObjectType", "UNKNOWN OBJECT")));
    }

    @Test
    public void testDetectors() throws Exception {

        Detector asn1Detector = new ASN1SequenceDetector();
        Detector pemDetector = new PemDetector();

        try (TikaInputStream tis = TikaInputStream.get(getStream("test-files/test_serverCert.der").readAllBytes())) {
            assertEquals(CryptoObjectMimeTypes.X509_CERT_TYPE, asn1Detector.detect(tis, new Metadata()));
            assertEquals(MediaType.OCTET_STREAM, pemDetector.detect(tis, new Metadata()));
        }
        try (TikaInputStream tis = TikaInputStream.get(getStream("test-files/test_serverPEM.pem").readAllBytes())) {
            assertEquals(CryptoObjectMimeTypes.X509_CERT_TYPE, pemDetector.detect(tis, new Metadata()));
            assertEquals(MediaType.OCTET_STREAM, asn1Detector.detect(tis, new Metadata()));
        }
        try (TikaInputStream tis = TikaInputStream.get(getStream("test-files/test_serverPKCS7.p7b").readAllBytes())) {
            assertEquals(CryptoObjectMimeTypes.PKCS7_SIGNED_DATA_TYPE, pemDetector.detect(tis, new Metadata()));
        }

        // indefinite-length sequence that is not a crypto object
        byte[] garbage = new byte[1024];
        garbage[0] = 0x30;
        garbage[1] = (byte) 0x80;
        try (TikaInputStream tis = TikaInputStream.get(garbage)) {
            assertEquals(MediaType.OCTET_STREAM, asn1Detector.detect(tis, new Metadata()));
        }

        // valid PEM armor with unknown content
        byte[] unknownPem = "-----BEGIN UNKNOWN OBJECT-----\nAQIDBAUGBwg=\n-----END UNKNOWN OBJECT-----\n".getBytes(StandardCharsets.US_ASCII);
        try (TikaInputStream tis = TikaInputStream.get(unknownPem)) {
            assertEquals(PemUtils.PEM_MIME, pemDetector.detect(tis, new Metadata()));
        }
    }

}
