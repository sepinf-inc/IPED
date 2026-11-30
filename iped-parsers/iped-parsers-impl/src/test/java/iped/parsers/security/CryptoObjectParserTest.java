package iped.parsers.security;

import org.bouncycastle.asn1.x500.style.BCStyle;
import org.bouncycastle.asn1.x500.RDN;
import org.bouncycastle.asn1.DERUTF8String;
import org.bouncycastle.asn1.DERPrintableString;
import iped.parsers.security.detector.KeystoreDetector;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.TimeZone;

import org.apache.commons.lang3.ArrayUtils;
import org.apache.tika.detect.Detector;
import org.apache.tika.exception.TikaException;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.BodyContentHandler;
import org.bouncycastle.pkcs.jcajce.JcaPKCS10CertificationRequestBuilder;
import org.bouncycastle.cert.jcajce.JcaX509ExtensionUtils;
import org.bouncycastle.asn1.x509.Extension;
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
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.cms.CMSProcessableByteArray;
import org.bouncycastle.cms.CMSSignedDataGenerator;
import org.bouncycastle.cms.jcajce.JcaSignerInfoGeneratorBuilder;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.bouncycastle.operator.jcajce.JcaDigestCalculatorProviderBuilder;
import org.junit.Test;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import iped.properties.ExtraProperties;
import iped.parsers.security.detector.ASN1SequenceDetector;
import iped.parsers.security.detector.PemDetector;
import iped.parsers.standard.StandardParser;
import iped.parsers.util.CertificateUtils;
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

            byte[] certBytes;
            try (InputStream certStream = getStream("test-files/test_serverCert.der")) {
                certBytes = certStream.readAllBytes();
            }
            X509CertificateHolder holder = new X509CertificateHolder(certBytes);

            assertEquals(CryptoObjectParser.TYPE_CERTIFICATE, metadata.get(CryptoObjectParser.META_OBJECT_TYPE));
            assertEquals(CertificateUtils.digestHex("SHA-1", certBytes), metadata.get("crypto:certificate:fingerprint:sha1"));
            assertEquals(CertificateUtils.digestHex("SHA-256", certBytes), metadata.get("crypto:certificate:fingerprint:sha256"));
            assertEquals(CertificateUtils.getPublicKeyId(holder.getSubjectPublicKeyInfo()), metadata.get(CryptoObjectParser.META_PUBLIC_KEY_ID));
            assertEquals(new BigInteger("12677675471164634689").toString(16).toUpperCase(), metadata.get("crypto:certificate:serialNumberHex"));
            assertEquals("pf.gov.br", metadata.get("crypto:certificate:subjectCommonName"));
            assertEquals("guilhermeandreuce@gmail.com", metadata.get("crypto:certificate:email"));
            assertEquals("RSA", metadata.get("crypto:certificate:publicKey:algorithm"));
            assertEquals("true", metadata.get("crypto:certificate:selfSigned"));
            assertTrue(hts.contains(Messages.getString("CryptoObjectParser.Cert.FingerprintSHA256")));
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

        assertEquals(CryptoObjectParser.TYPE_CRL, metadata.get(CryptoObjectParser.META_OBJECT_TYPE));
        assertEquals("0", metadata.get("crypto:crl:revokedCount"));
        assertEquals("SHA256WITHRSA", metadata.get("crypto:crl:signatureAlgorithm"));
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

        assertEquals(CryptoObjectParser.TYPE_CMS, metadata.get(CryptoObjectParser.META_OBJECT_TYPE));
        assertEquals("signedAndEnvelopedData", metadata.get("crypto:cms:contentType"));
        assertEquals(1, embedded.size());
        assertTrue(Arrays.equals(certBytes, embedded.get(0)));
    }

    @Test
    public void testPemWithByteOrderMark() throws Exception {
        byte[] pem = getStream("test-files/test_serverPEM.pem").readAllBytes();
        byte[] data = new byte[pem.length + 3];
        data[0] = (byte) 0xEF;
        data[1] = (byte) 0xBB;
        data[2] = (byte) 0xBF;
        System.arraycopy(pem, 0, data, 3, pem.length);

        Metadata metadata = parse(data);
        assertEquals(CryptoObjectParser.TYPE_CERTIFICATE, metadata.get(CryptoObjectParser.META_OBJECT_TYPE));
        try (TikaInputStream tis = TikaInputStream.get(data)) {
            assertEquals(CryptoObjectMimeTypes.X509_CERT_TYPE, new PemDetector().detect(tis, new Metadata()));
        }

        // data that is not a crypto object is marked as unknown
        metadata = parse("not a crypto object".getBytes(StandardCharsets.US_ASCII));
        assertEquals(CryptoObjectParser.TYPE_UNKNOWN, metadata.get(CryptoObjectParser.META_OBJECT_TYPE));
    }

    @Test
    public void testNameHash() throws Exception {
        // names that differ only in the string type and case of their values are the same name
        X500Name utf8 = new X500Name(new RDN[] { new RDN(BCStyle.CN, new DERUTF8String("Test CA")) });
        X500Name printable = new X500Name(new RDN[] { new RDN(BCStyle.CN, new DERPrintableString("test ca")) });
        assertNotNull(CertificateUtils.getNameHash(utf8));
        assertEquals(CertificateUtils.getNameHash(utf8), CertificateUtils.getNameHash(printable));
        assertFalse(CertificateUtils.getNameHash(utf8).equals(CertificateUtils.getNameHash(new X500Name("CN=Other CA"))));
        assertNull(CertificateUtils.getNameHash(new X500Name(new RDN[0])));
    }

    @Test
    public void testUnknownPemObject() throws Exception {

        String pem = "-----BEGIN UNKNOWN OBJECT-----\nAQIDBAUGBwg=\n-----END UNKNOWN OBJECT-----\n";

        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        parseCollectingEmbedded(pem.getBytes(StandardCharsets.US_ASCII), metadata, handler);

        assertEquals(CryptoObjectParser.TYPE_UNKNOWN, metadata.get(CryptoObjectParser.META_OBJECT_TYPE));
        assertTrue(handler.toString().contains(Messages.getString("CryptoObjectParser.UnknownObjectType", "UNKNOWN OBJECT")));
    }

    @Test
    public void testKeysAndSignedData() throws Exception {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));

        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair keyPair = generator.generateKeyPair();
        ContentSigner signer = new JcaContentSignerBuilder("SHA256withRSA").build(keyPair.getPrivate());

        X500Name name = new X500Name("CN=Test Signer");
        X509CertificateHolder cert = new JcaX509v3CertificateBuilder(name, BigInteger.valueOf(0x1234), new Date(1622568518000L),
                new Date(1625160518000L), name, keyPair.getPublic()).build(signer);
        String publicKeyId = CertificateUtils.getPublicKeyId(cert.getSubjectPublicKeyInfo());

        // private key
        Metadata metadata = new Metadata();
        parseCollectingEmbedded(keyPair.getPrivate().getEncoded(), metadata, new BodyContentHandler());
        assertEquals(CryptoObjectParser.TYPE_PRIVATE_KEY, metadata.get(CryptoObjectParser.META_OBJECT_TYPE));
        assertEquals("RSA", metadata.get("crypto:key:algorithm"));
        assertEquals("2048", metadata.get("crypto:key:keySize"));
        assertEquals("false", metadata.get("crypto:key:encrypted"));
        assertEquals(publicKeyId, metadata.get(CryptoObjectParser.META_PUBLIC_KEY_ID));

        // public key
        metadata = new Metadata();
        parseCollectingEmbedded(keyPair.getPublic().getEncoded(), metadata, new BodyContentHandler());
        assertEquals(CryptoObjectParser.TYPE_PUBLIC_KEY, metadata.get(CryptoObjectParser.META_OBJECT_TYPE));
        assertEquals("2048", metadata.get("crypto:key:keySize"));
        assertEquals(publicKeyId, metadata.get(CryptoObjectParser.META_PUBLIC_KEY_ID));

        // certificate
        metadata = new Metadata();
        parseCollectingEmbedded(cert.getEncoded(), metadata, new BodyContentHandler());
        assertEquals(publicKeyId, metadata.get(CryptoObjectParser.META_PUBLIC_KEY_ID));
        assertEquals("1234", metadata.get("crypto:certificate:serialNumberHex"));
        assertEquals("2048", metadata.get("crypto:certificate:publicKey:keySize"));
        assertEquals("true", metadata.get("crypto:certificate:selfSigned"));
        assertEquals("false", metadata.get("crypto:certificate:isCA"));

        // signed data with attached content
        byte[] content = "signed content".getBytes(StandardCharsets.US_ASCII);
        CMSSignedDataGenerator cmsGenerator = new CMSSignedDataGenerator();
        cmsGenerator.addSignerInfoGenerator(
                new JcaSignerInfoGeneratorBuilder(new JcaDigestCalculatorProviderBuilder().build()).build(signer, cert));
        cmsGenerator.addCertificate(cert);
        byte[] signedData = cmsGenerator.generate(new CMSProcessableByteArray(content), true).getEncoded();

        metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        List<byte[]> embedded = parseCollectingEmbedded(signedData, metadata, handler);

        assertEquals(CryptoObjectParser.TYPE_CMS, metadata.get(CryptoObjectParser.META_OBJECT_TYPE));
        assertEquals("signedData", metadata.get("crypto:cms:contentType"));
        assertEquals("false", metadata.get("crypto:cms:detached"));
        assertEquals("CN=Test Signer", metadata.get("crypto:cms:signers"));
        assertEquals("1234", metadata.get("crypto:cms:signer:serialNumber"));
        assertEquals("SHA256", metadata.get("crypto:cms:digestAlgorithm"));
        assertNotNull(metadata.get("crypto:cms:signingTime"));
        assertEquals(2, embedded.size());
        assertTrue(Arrays.equals(cert.getEncoded(), embedded.get(0)));
        assertTrue(Arrays.equals(content, embedded.get(1)));
        assertTrue(handler.toString().contains(Messages.getString("CryptoObjectParser.CMS.SigningTime")));
    }

    private static Metadata parse(byte[] data) throws Exception {
        Metadata metadata = new Metadata();
        parseCollectingEmbedded(data, metadata, new BodyContentHandler());
        return metadata;
    }

    /**
     * @return true if any link of the referencing object matches a query rebuilt from the referenced object
     */
    private static boolean references(Metadata referencing, Metadata referenced) {
        List<String> links = Arrays.asList(referencing.getValues(ExtraProperties.LINKED_ITEMS));
        return CryptoObjectLinks.getReferencedByQueries(referenced::getValues).stream().anyMatch(links::contains);
    }

    @Test
    public void testLinkedItems() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair caKeyPair = generator.generateKeyPair();
        KeyPair keyPair = generator.generateKeyPair();
        KeyPair otherKeyPair = generator.generateKeyPair();
        ContentSigner caSigner = new JcaContentSignerBuilder("SHA256withRSA").build(caKeyPair.getPrivate());
        ContentSigner signer = new JcaContentSignerBuilder("SHA256withRSA").build(keyPair.getPrivate());
        JcaX509ExtensionUtils extensionUtils = new JcaX509ExtensionUtils();
        Date notBefore = new Date(1622568518000L);
        Date notAfter = new Date(1625160518000L);

        X500Name caName = new X500Name("CN=Test CA");
        X500Name name = new X500Name("CN=Test Subject");
        X509CertificateHolder caCert = new JcaX509v3CertificateBuilder(caName, BigInteger.ONE, notBefore, notAfter, caName, caKeyPair.getPublic())
                .addExtension(Extension.subjectKeyIdentifier, false, extensionUtils.createSubjectKeyIdentifier(caKeyPair.getPublic()))
                .build(caSigner);
        X509CertificateHolder cert = new JcaX509v3CertificateBuilder(caName, BigInteger.valueOf(0xABCD), notBefore, notAfter, name,
                keyPair.getPublic())
                        .addExtension(Extension.authorityKeyIdentifier, false, extensionUtils.createAuthorityKeyIdentifier(caKeyPair.getPublic()))
                        .build(caSigner);
        // issued by the same CA, but without the authority key identifier
        X509CertificateHolder certWithoutKeyId = new JcaX509v3CertificateBuilder(caName, BigInteger.valueOf(0xABCE), notBefore, notAfter, name,
                otherKeyPair.getPublic()).build(caSigner);
        byte[] crl = new X509v2CRLBuilder(caName, notBefore).build(caSigner).getEncoded();
        byte[] csr = new JcaPKCS10CertificationRequestBuilder(name, keyPair.getPublic()).build(signer).getEncoded();

        CMSSignedDataGenerator cmsGenerator = new CMSSignedDataGenerator();
        cmsGenerator.addSignerInfoGenerator(
                new JcaSignerInfoGeneratorBuilder(new JcaDigestCalculatorProviderBuilder().build()).build(signer, cert));
        byte[] signedData = cmsGenerator.generate(new CMSProcessableByteArray(new byte[] { 1, 2, 3 }), true).getEncoded();

        Metadata caCertMeta = parse(caCert.getEncoded());
        Metadata certMeta = parse(cert.getEncoded());
        Metadata certWithoutKeyIdMeta = parse(certWithoutKeyId.getEncoded());
        Metadata crlMeta = parse(crl);
        Metadata csrMeta = parse(csr);
        Metadata privateKeyMeta = parse(keyPair.getPrivate().getEncoded());
        Metadata publicKeyMeta = parse(keyPair.getPublic().getEncoded());
        Metadata otherKeyMeta = parse(otherKeyPair.getPrivate().getEncoded());
        Metadata cmsMeta = parse(signedData);

        assertNotNull(certMeta.get(CryptoObjectLinks.META_CERT_ISSUER_NAME_HASH));
        assertEquals(caCertMeta.get(CryptoObjectLinks.META_CERT_SUBJECT_NAME_HASH), certMeta.get(CryptoObjectLinks.META_CERT_ISSUER_NAME_HASH));
        assertEquals(caCertMeta.get(CryptoObjectLinks.META_CERT_SUBJECT_NAME_HASH), crlMeta.get(CryptoObjectLinks.META_CRL_ISSUER_NAME_HASH));

        // certificate -> issuer, CRL of the issuer and objects with the same public key
        assertTrue(references(certMeta, caCertMeta));
        assertTrue(references(certMeta, crlMeta));
        assertTrue(references(certMeta, privateKeyMeta));
        assertTrue(references(certMeta, publicKeyMeta));
        assertTrue(references(certMeta, csrMeta));
        assertFalse(references(certMeta, otherKeyMeta));
        assertFalse(references(certMeta, certWithoutKeyIdMeta));

        // the issuer is found by its name if there is no authority key identifier
        assertTrue(references(certWithoutKeyIdMeta, caCertMeta));
        assertTrue(references(certWithoutKeyIdMeta, crlMeta));
        assertTrue(references(certWithoutKeyIdMeta, otherKeyMeta));
        assertFalse(references(certWithoutKeyIdMeta, privateKeyMeta));

        // a self signed certificate does not reference an issuer, only its CRLs
        assertFalse(references(caCertMeta, certMeta));
        assertTrue(references(caCertMeta, crlMeta));

        // CRL -> issuer
        assertTrue(references(crlMeta, caCertMeta));
        assertFalse(references(crlMeta, certMeta));

        // keys and request -> objects with the same public key
        assertTrue(references(privateKeyMeta, certMeta));
        assertTrue(references(privateKeyMeta, csrMeta));
        assertTrue(references(publicKeyMeta, privateKeyMeta));
        assertTrue(references(csrMeta, certMeta));
        assertFalse(references(privateKeyMeta, caCertMeta));

        // objects of the same type are not linked by the public key, they would be copies of the same object
        assertFalse(references(certMeta, certMeta));
        assertFalse(references(privateKeyMeta, privateKeyMeta));
        assertFalse(references(csrMeta, csrMeta));

        // CMS -> signer certificate, identified by issuer and serial number
        assertTrue(references(cmsMeta, certMeta));
        assertFalse(references(cmsMeta, certWithoutKeyIdMeta));
        assertFalse(references(cmsMeta, caCertMeta));

        // the colons of the field names are escaped in the queries
        for (String link : certMeta.getValues(ExtraProperties.LINKED_ITEMS)) {
            assertTrue(link, link.contains("crypto\\:"));
        }
    }

    private static byte[] createPKCS12(KeyPair keyPair, X509CertificateHolder cert, String password) throws Exception {
        KeyStore keyStore = KeyStore.getInstance("PKCS12", new BouncyCastleProvider());
        keyStore.load(null, null);
        keyStore.setKeyEntry("test", keyPair.getPrivate(), password.toCharArray(),
                new java.security.cert.Certificate[] { new JcaX509CertificateConverter().getCertificate(cert) });
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        keyStore.store(out, password.toCharArray());
        return out.toByteArray();
    }

    @Test
    public void testPKCS12() throws Exception {

        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair keyPair = generator.generateKeyPair();
        X500Name name = new X500Name("CN=Test PKCS12");
        X509CertificateHolder cert = new JcaX509v3CertificateBuilder(name, BigInteger.ONE, new Date(1622568518000L), new Date(1625160518000L), name,
                keyPair.getPublic()).build(new JcaContentSignerBuilder("SHA256withRSA").build(keyPair.getPrivate()));

        // the certificate is encrypted with an unknown password, only the encrypted private key is extracted
        byte[] data = createPKCS12(keyPair, cert, "secret");
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        List<byte[]> embedded = parseCollectingEmbedded(data, metadata, handler);

        assertEquals(CryptoObjectParser.TYPE_PKCS12, metadata.get(CryptoObjectParser.META_OBJECT_TYPE));
        assertNotNull(metadata.get("crypto:pkcs12:macAlgorithm"));
        assertNotNull(metadata.get("crypto:pkcs12:encryptionAlgorithm"));
        assertEquals("true", metadata.get("crypto:pkcs12:passwordRequired"));
        assertEquals(1, embedded.size());
        assertTrue(handler.toString().contains(Messages.getString("CryptoObjectParser.PKCS12.MacAlgorithm")));

        Metadata keyMetadata = new Metadata();
        parseCollectingEmbedded(embedded.get(0), keyMetadata, new BodyContentHandler());
        assertEquals(CryptoObjectParser.TYPE_ENCRYPTED_PRIVATE_KEY, keyMetadata.get(CryptoObjectParser.META_OBJECT_TYPE));

        try (TikaInputStream tis = TikaInputStream.get(data)) {
            assertEquals(KeystoreParser.PKCS12_MIME, new ASN1SequenceDetector().detect(tis, new Metadata()));
        }

        // with an empty password the certificate is also extracted
        data = createPKCS12(keyPair, cert, "");
        metadata = new Metadata();
        embedded = parseCollectingEmbedded(data, metadata, new BodyContentHandler());

        assertEquals("false", metadata.get("crypto:pkcs12:passwordRequired"));
        assertEquals("true", metadata.get("crypto:pkcs12:expanded"));
        assertEquals(2, embedded.size());
        assertTrue(embedded.stream().anyMatch(e -> Arrays.equals(e, safeEncoded(cert))));

        // the default keystore password "changeit" is also tried
        data = createPKCS12(keyPair, cert, "changeit");
        metadata = new Metadata();
        handler = new BodyContentHandler();
        embedded = parseCollectingEmbedded(data, metadata, handler);

        assertEquals("false", metadata.get("crypto:pkcs12:passwordRequired"));
        assertEquals(2, embedded.size());
        assertTrue(embedded.stream().anyMatch(e -> Arrays.equals(e, safeEncoded(cert))));
        assertTrue(handler.toString().contains(Messages.getString("CryptoObjectParser.PKCS12.DefaultPassword").replace("({0})", "").trim()));
    }

    private static byte[] createKeystore(KeyStore keyStore, KeyPair keyPair, X509CertificateHolder cert, boolean secretKey) throws Exception {
        char[] password = "secret".toCharArray();
        java.security.cert.Certificate certificate = new JcaX509CertificateConverter().getCertificate(cert);
        keyStore.load(null, null);
        keyStore.setCertificateEntry("trusted", certificate);
        keyStore.setKeyEntry("private", keyPair.getPrivate(), password, new java.security.cert.Certificate[] { certificate });
        if (secretKey) {
            keyStore.setKeyEntry("symmetric", new SecretKeySpec(new byte[16], "AES"), password, null);
        }
        keyStore.setCertificateEntry("zlast", certificate);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        keyStore.store(out, password);
        return out.toByteArray();
    }

    @Test
    public void testKeystores() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair keyPair = generator.generateKeyPair();
        X500Name name = new X500Name("CN=Test Keystore");
        X509CertificateHolder cert = new JcaX509v3CertificateBuilder(name, BigInteger.TEN, new Date(1622568518000L), new Date(1625160518000L), name,
                keyPair.getPublic()).build(new JcaContentSignerBuilder("SHA256withRSA").build(keyPair.getPrivate()));

        // JKS: trusted certificates and a private key with its chain
        byte[] jks = createKeystore(KeyStore.getInstance("JKS"), keyPair, cert, false);
        Metadata metadata = new Metadata();
        ContentHandler handler = new BodyContentHandler();
        List<byte[]> embedded = parseCollectingEmbedded(jks, metadata, handler);

        assertEquals(CryptoObjectParser.TYPE_KEYSTORE, metadata.get(CryptoObjectParser.META_OBJECT_TYPE));
        assertEquals("JKS", metadata.get("crypto:keystore:format"));
        assertEquals("3", metadata.get("crypto:keystore:entryCount"));
        List<String> aliases = Arrays.asList(metadata.getValues("crypto:keystore:alias"));
        assertTrue(aliases.containsAll(Arrays.asList("trusted", "private", "zlast")));
        // 3 certificates and the encrypted private key
        assertEquals(4, embedded.size());
        assertEquals(3, embedded.stream().filter(e -> Arrays.equals(e, safeEncoded(cert))).count());
        byte[] encryptedKey = embedded.stream().filter(e -> !Arrays.equals(e, safeEncoded(cert))).findFirst().get();
        Metadata keyMetadata = parse(encryptedKey);
        assertEquals(CryptoObjectParser.TYPE_ENCRYPTED_PRIVATE_KEY, keyMetadata.get(CryptoObjectParser.META_OBJECT_TYPE));
        assertEquals("JKS Key Protector", keyMetadata.get("crypto:key:encryptionAlgorithm"));
        assertFalse(handler.toString().contains(Messages.getString("CryptoObjectParser.Keystore.Incomplete")));
        assertEquals(KeystoreDecoder.JKS_MIME, new KeystoreDetector().detect(TikaInputStream.get(jks), new Metadata()));

        // JCEKS: the secret key is a serialized object, which is not decoded
        byte[] jceks = createKeystore(KeyStore.getInstance("JCEKS"), keyPair, cert, true);
        metadata = new Metadata();
        embedded = parseCollectingEmbedded(jceks, metadata, new BodyContentHandler());
        assertEquals("JCEKS", metadata.get("crypto:keystore:format"));
        assertTrue(Arrays.asList(metadata.getValues("crypto:keystore:alias")).contains("symmetric"));
        assertTrue(embedded.size() >= 1);
        assertEquals(KeystoreDecoder.JCEKS_MIME, new KeystoreDetector().detect(TikaInputStream.get(jceks), new Metadata()));

        // BKS: the keys are sealed with the password, only the certificates are extracted
        for (String type : new String[] { "BKS" }) {
            byte[] bks = createKeystore(KeyStore.getInstance(type, new BouncyCastleProvider()), keyPair, cert, true);
            metadata = new Metadata();
            handler = new BodyContentHandler();
            embedded = parseCollectingEmbedded(bks, metadata, handler);
            assertEquals(CryptoObjectParser.TYPE_KEYSTORE, metadata.get(CryptoObjectParser.META_OBJECT_TYPE));
            assertEquals("BKS", metadata.get("crypto:keystore:format"));
            assertEquals("4", metadata.get("crypto:keystore:entryCount"));
            assertEquals(3, embedded.size());
            assertTrue(embedded.stream().allMatch(e -> Arrays.equals(e, safeEncoded(cert))));
            assertFalse(handler.toString().contains(Messages.getString("CryptoObjectParser.Keystore.Incomplete")));
            assertEquals(KeystoreDecoder.BKS_MIME, new KeystoreDetector().detect(TikaInputStream.get(bks), new Metadata()));

            // a truncated keystore keeps the entries already decoded
            metadata = new Metadata();
            handler = new BodyContentHandler();
            parseCollectingEmbedded(Arrays.copyOf(bks, bks.length / 2), metadata, handler);
            assertEquals("BKS", metadata.get("crypto:keystore:format"));
            assertTrue(handler.toString().contains(Messages.getString("CryptoObjectParser.Keystore.Incomplete")));
        }

        // with the extraction of entries disabled, the keystore is still parsed but nothing is extracted
        CryptoObjectParser parser = new CryptoObjectParser();
        parser.setExpandKeystores(false);
        metadata = new Metadata();
        handler = new BodyContentHandler();
        List<byte[]> notExtracted = new ArrayList<>();
        ParseContext context = new ParseContext();
        context.set(EmbeddedDocumentExtractor.class, new EmbeddedDocumentExtractor() {
            public boolean shouldParseEmbedded(Metadata m) {
                return true;
            }

            public void parseEmbedded(InputStream stream, ContentHandler h, Metadata m, boolean outputHtml) throws IOException {
                notExtracted.add(stream.readAllBytes());
            }
        });
        parser.parse(new ByteArrayInputStream(jks), handler, metadata, context);
        assertEquals(CryptoObjectParser.TYPE_KEYSTORE, metadata.get(CryptoObjectParser.META_OBJECT_TYPE));
        assertEquals("false", metadata.get("crypto:keystore:expanded"));
        assertEquals("3", metadata.get("crypto:keystore:entryCount"));
        assertTrue(Arrays.asList(metadata.getValues("crypto:keystore:alias")).contains("private"));
        assertTrue(notExtracted.isEmpty());
        assertTrue(handler.toString().contains(Messages.getString("CryptoObjectParser.Keystore.NotExpanded")));

        // other data is not detected as a keystore
        assertEquals(MediaType.OCTET_STREAM, new KeystoreDetector().detect(TikaInputStream.get(cert.getEncoded()), new Metadata()));
        assertEquals(MediaType.OCTET_STREAM, new KeystoreDetector().detect(TikaInputStream.get(new byte[64]), new Metadata()));
    }

    private static byte[] safeEncoded(X509CertificateHolder cert) {
        try {
            return cert.getEncoded();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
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

    private static byte[] largePem(String label, int objects, int objectSize) {
        StringBuilder sb = new StringBuilder();
        String base64Line = "A".repeat(64) + "\n";
        for (int i = 0; i < objects; i++) {
            sb.append("-----BEGIN ").append(label).append("-----\n");
            for (int size = 0; size < objectSize; size += base64Line.length()) {
                sb.append(base64Line);
            }
            sb.append("-----END ").append(label).append("-----\n");
        }
        return sb.toString().getBytes(StandardCharsets.US_ASCII);
    }

    @Test
    public void testPemDetectorWithLargeFiles() throws Exception {
        Detector pemDetector = new PemDetector();
        int large = PemDetector.MAX_BYTES_TO_DECODE * 2;

        // single objects too large to be decoded are detected by their label
        try (TikaInputStream tis = TikaInputStream.get(largePem("X509 CRL", 1, large))) {
            assertEquals(CryptoObjectMimeTypes.X509_CRL_TYPE, pemDetector.detect(tis, new Metadata()));
            // the stream is not consumed
            assertEquals('-', tis.read());
        }
        try (TikaInputStream tis = TikaInputStream.get(largePem("PKCS7", 1, large))) {
            assertEquals(PemUtils.PEM_MIME, pemDetector.detect(tis, new Metadata()));
        }

        // OpenPGP armored data is left to other detectors, as when it is small
        try (TikaInputStream tis = TikaInputStream.get(largePem("PGP PUBLIC KEY BLOCK", 1, large))) {
            assertEquals(MediaType.OCTET_STREAM, pemDetector.detect(tis, new Metadata()));
        }

        // many objects, like a bundle of certificates
        try (TikaInputStream tis = TikaInputStream.get(largePem("CERTIFICATE", large / 1024, 1024))) {
            assertEquals(PemUtils.PEM_MIME, pemDetector.detect(tis, new Metadata()));
        }

        // a small object followed by a large one
        byte[] small = getStream("test-files/test_serverPEM.pem").readAllBytes();
        byte[] mixed = ArrayUtils.addAll(small, largePem("X509 CRL", 1, large));
        try (TikaInputStream tis = TikaInputStream.get(mixed)) {
            assertEquals(PemUtils.PEM_MIME, pemDetector.detect(tis, new Metadata()));
        }
    }

}
