package iped.parsers.security;

import static iped.parsers.util.Messages.getOrDefault;
import static iped.parsers.util.Messages.getString;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.cert.CRLException;
import java.security.cert.CertificateEncodingException;
import java.security.cert.CertificateParsingException;
import java.security.cert.X509CRL;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.apache.commons.lang3.StringUtils;
import org.apache.tika.exception.TikaException;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.extractor.ParsingEmbeddedDocumentExtractor;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.AbstractParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.XHTMLContentHandler;
import org.bouncycastle.asn1.ASN1Encodable;
import org.bouncycastle.asn1.ASN1ObjectIdentifier;
import org.bouncycastle.asn1.ASN1OctetString;
import org.bouncycastle.asn1.ASN1Sequence;
import org.bouncycastle.asn1.ASN1Set;
import org.bouncycastle.asn1.ASN1TaggedObject;
import org.bouncycastle.asn1.cms.AuthenticatedData;
import org.bouncycastle.asn1.cms.CMSObjectIdentifiers;
import org.bouncycastle.asn1.cms.ContentInfo;
import org.bouncycastle.asn1.pkcs.EncryptedPrivateKeyInfo;
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo;
import org.bouncycastle.asn1.util.ASN1Dump;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.Certificate;
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo;
import org.bouncycastle.asn1.x9.X9ECParameters;
import org.bouncycastle.cert.X509AttributeCertificateHolder;
import org.bouncycastle.cert.X509CRLHolder;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateHolder;
import org.bouncycastle.cert.jcajce.JcaX509ExtensionUtils;
import org.bouncycastle.cms.CMSEnvelopedData;
import org.bouncycastle.cms.CMSException;
import org.bouncycastle.cms.CMSSignedData;
import org.bouncycastle.cms.CMSTypedData;
import org.bouncycastle.cms.PKIXRecipientId;
import org.bouncycastle.cms.RecipientId;
import org.bouncycastle.cms.RecipientInformation;
import org.bouncycastle.cms.SignerInformation;
import org.bouncycastle.openssl.PEMEncryptedKeyPair;
import org.bouncycastle.openssl.PEMKeyPair;
import org.bouncycastle.openssl.X509TrustedCertificateBlock;
import org.bouncycastle.operator.AlgorithmNameFinder;
import org.bouncycastle.operator.DefaultAlgorithmNameFinder;
import org.bouncycastle.pkcs.PKCS10CertificationRequest;
import org.bouncycastle.pkcs.PKCS8EncryptedPrivateKeyInfo;
import org.bouncycastle.util.encoders.Hex;
import org.bouncycastle.util.io.pem.PemObject;
import org.bouncycastle.util.io.pem.PemWriter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import iped.parsers.security.icpbrasil.PessoaFisicaDataParser.PessoaFisicaField;
import iped.parsers.security.icpbrasil.X509OtherName;
import iped.parsers.util.CertificateUtils;
import iped.parsers.util.HtmlTableWriter;
import iped.utils.DateUtil;

public class CryptoObjectParser extends AbstractParser {

    private static final long serialVersionUID = 5607548651956823436L;

    private static final Logger logger = LoggerFactory.getLogger(CryptoObjectParser.class);

    private static final Set<MediaType> SUPPORTED_TYPES = MediaType.set(//
            PemUtils.PEM_MIME, //
            ASN1SequenceUtils.ASN1_SEQUENCE_MIME, //
            CryptoObjectMimeTypes.X509_CERT_TYPE, //
            CryptoObjectMimeTypes.X509_CERT_TIKA_TYPE, //
            CryptoObjectMimeTypes.X509_CRL_TYPE, //
            CryptoObjectMimeTypes.PKCS10_TYPE, //
            CryptoObjectMimeTypes.PKCS7_DATA_TYPE, //
            CryptoObjectMimeTypes.PKCS7_SIGNED_DATA_TYPE, //
            CryptoObjectMimeTypes.PKCS8_UNENCRYPTED_TYPE, //
            CryptoObjectMimeTypes.PKCS8_ENCRYPTED_TYPE //
    );

    private static final AlgorithmNameFinder ALGORITHM_NAME_FINDER = new DefaultAlgorithmNameFinder();

    private static final String META_PREFIX = "crypto:";
    private static final String META_OBJECT_PREFIX = META_PREFIX + "object:";
    private static final String META_CERT_PREFIX = META_PREFIX + "certificate:";
    private static final String META_CRL_PREFIX = META_PREFIX + "crl:";
    private static final String META_CSR_PREFIX = META_PREFIX + "csr:";
    private static final String META_KEY_PREFIX = META_PREFIX + "key:";
    private static final String META_CMS_PREFIX = META_PREFIX + "cms:";

    private static final String META_OBJECT_CLASS = META_OBJECT_PREFIX + "class";

    public static final Map<ASN1ObjectIdentifier, String> OID_TO_NAME = new HashMap<>();
    public static final Map<Integer, String> RECEIPIENT_ID_TO_NAME = new HashMap<>();
    static {
        OID_TO_NAME.put(CMSObjectIdentifiers.data, "data");
        OID_TO_NAME.put(CMSObjectIdentifiers.signedData, "signedData");
        OID_TO_NAME.put(CMSObjectIdentifiers.envelopedData, "envelopedData");
        OID_TO_NAME.put(CMSObjectIdentifiers.signedAndEnvelopedData, "signedAndEnvelopedData");
        OID_TO_NAME.put(CMSObjectIdentifiers.digestedData, "digestedData");
        OID_TO_NAME.put(CMSObjectIdentifiers.encryptedData, "encryptedData");
        OID_TO_NAME.put(CMSObjectIdentifiers.authenticatedData, "authenticatedData");
        OID_TO_NAME.put(CMSObjectIdentifiers.compressedData, "compressedData");
        OID_TO_NAME.put(CMSObjectIdentifiers.authEnvelopedData, "authEnvelopedData");
        OID_TO_NAME.put(CMSObjectIdentifiers.timestampedData, "timestampedData");
        OID_TO_NAME.put(CMSObjectIdentifiers.zlibCompress, "zlibCompress");

        RECEIPIENT_ID_TO_NAME.put(RecipientId.kek, "kek");
        RECEIPIENT_ID_TO_NAME.put(RecipientId.kem, "kem");
        RECEIPIENT_ID_TO_NAME.put(RecipientId.keyAgree, "keyAgree");
        RECEIPIENT_ID_TO_NAME.put(RecipientId.keyTrans, "keyTrans");
        RECEIPIENT_ID_TO_NAME.put(RecipientId.password, "password");
    }

    private DateFormat createDateFormat() {
        return new SimpleDateFormat(getString("CryptoObjectParser.DateFormat"));
    }

    private EmbeddedDocumentExtractor createdEmbeddedDocumentExtractor(ParseContext context) {
        return context.get(EmbeddedDocumentExtractor.class, new ParsingEmbeddedDocumentExtractor(context));
    }

    @Override
    public Set<MediaType> getSupportedTypes(ParseContext context) {
        return SUPPORTED_TYPES;
    }

    @Override
    public void parse(InputStream stream, ContentHandler handler, Metadata metadata, ParseContext context)
            throws IOException, SAXException, TikaException {

        // objects are fully decoded in memory, so limit the amount of data read
        byte[] bytes = stream.readNBytes(CryptoObjectDecoder.MAX_OBJECT_SIZE + 1);
        if (bytes.length > CryptoObjectDecoder.MAX_OBJECT_SIZE) {
            throw new TikaException("Crypto object larger than " + CryptoObjectDecoder.MAX_OBJECT_SIZE + " bytes");
        }
        ByteArrayInputStream bytesStream = new ByteArrayInputStream(bytes);

        Object result = null;
        if (PemUtils.isPossiblyPem(bytesStream, metadata)) {
            result = CryptoObjectDecoder.getInstance().parsePem(bytesStream);
        }

        if (result == null) {
            if (ASN1SequenceUtils.isPotentiallyValidASN1Sequence(bytesStream)) {
                result = CryptoObjectDecoder.getInstance().parseObject(bytes);
            }
        }

        XHTMLContentHandler xhtml = new XHTMLContentHandler(handler, metadata);
        xhtml.startDocument();

        xhtml.element("style", //
                "table {border-collapse: collapse} " + //
                        "table, td, th {border: 1px solid black; padding: 5px} " + //
                        "pre { padding: 10px 15px; border: 2px solid black; background-color: #EEE} " + // ;
                        "ol, ul {margin: 2px; padding-left: 25px } " + //
                        "th {text-align:left; min-width: 150px; background-color: #CCC} " //
        );

        try {
            if (result != null) {
                if (result instanceof List) {
                    processObjectsList((List<?>) result, xhtml, metadata, context);
                } else {
                    processObject(result, xhtml, metadata, context);
                }
            } else {
                xhtml.element("p", getString("CryptoObjectParser.NoResultParsed"));
            }
        } catch (GeneralSecurityException e) {
            logger.error("Error parsing object", e);
            xhtml.element("p", getString("CryptoObjectParser.ErrorParsingObject", String.valueOf(e.getMessage())));
        } catch (Exception e) {
            logger.error("Error parsing object", e);
            xhtml.element("p", getString("CryptoObjectParser.ErrorParsingObject", String.valueOf(e.getMessage())));
            throw e;
        } finally {
            xhtml.endDocument();
        }
    }

    protected void processObjectsList(List<?> list, XHTMLContentHandler xhtml, Metadata metadata, ParseContext context)
            throws TikaException, SAXException, IOException {

        if (list.isEmpty()) {
            xhtml.element("p", getString("CryptoObjectParser.NoObjectsInList"));
        } else {
            EmbeddedDocumentExtractor extractor = createdEmbeddedDocumentExtractor(context);
            int index = 0;
            // lists the type of each object, which are extracted as subitems
            xhtml.startElement("ol");
            for (Object object : list) {
                if (object instanceof PemObject) {
                    xhtml.element("li", ((PemObject) object).getType());
                    addEmbbeddedObject((PemObject) object, index++, extractor);
                } else {
                    logger.warn("Unexpected object in the list: " + object.getClass());
                }
            }
            xhtml.endElement("ol");
        }
    }

    protected void processObject(Object cryptoObject, XHTMLContentHandler xhtml, Metadata metadata, ParseContext context)
            throws TikaException, SAXException, IOException, GeneralSecurityException {

        if (cryptoObject instanceof X509Certificate) {
            processCertificate((X509Certificate) cryptoObject, xhtml, metadata, context);

        } else if (cryptoObject instanceof X509CRL) {
            processCRL((X509CRL) cryptoObject, xhtml, metadata, context);

        } else if (cryptoObject instanceof ContentInfo) {
            processContentInfo((ContentInfo) cryptoObject, xhtml, metadata, context);

        } else if (cryptoObject instanceof X509AttributeCertificateHolder) {
            processAttributeCertificateHolder((X509AttributeCertificateHolder) cryptoObject, metadata, xhtml, context);

        } else if (cryptoObject instanceof PKCS10CertificationRequest) {
            processCSR((PKCS10CertificationRequest) cryptoObject, xhtml, metadata, context);

        } else if (cryptoObject instanceof PrivateKey) {
            processPrivateKey((PrivateKey) cryptoObject, xhtml, metadata, context);

        } else if (cryptoObject instanceof PublicKey) {
            processPublicKey((PublicKey) cryptoObject, xhtml, metadata, context);

        } else if (cryptoObject instanceof PEMKeyPair) {
            processPEMKeyPair((PEMKeyPair) cryptoObject, xhtml, metadata, context);

        } else if (cryptoObject instanceof SubjectPublicKeyInfo) {
            processSubjectPublicKeyInfo((SubjectPublicKeyInfo) cryptoObject, xhtml, metadata, context);

        } else if (cryptoObject instanceof PrivateKeyInfo) {
            processPrivateKeyInfo((PrivateKeyInfo) cryptoObject, xhtml, metadata, context);

        } else if (cryptoObject instanceof EncryptedPrivateKeyInfo) {
            processEncryptedPrivateKeyInfo((EncryptedPrivateKeyInfo) cryptoObject, xhtml, metadata, context);

        } else if (cryptoObject instanceof PKCS8EncryptedPrivateKeyInfo) {
            processPKCS8EncryptedPrivateKeyInfo((PKCS8EncryptedPrivateKeyInfo) cryptoObject, xhtml, metadata, context);

        } else if (cryptoObject instanceof PEMEncryptedKeyPair) {
            processEncryptedKeyPair((PEMEncryptedKeyPair) cryptoObject, xhtml, metadata, context);

        } else if (cryptoObject instanceof X9ECParameters) {
            processECParameters((X9ECParameters) cryptoObject, xhtml, metadata, context);

        } else if (cryptoObject instanceof ASN1ObjectIdentifier) {
            processASN1ObjectIdentifier((ASN1ObjectIdentifier) cryptoObject, xhtml, metadata, context);

        } else if (cryptoObject instanceof X509TrustedCertificateBlock) {
            processTrustedCertificateBlock((X509TrustedCertificateBlock) cryptoObject, xhtml, metadata, context);

        } else {
            metadata.set(META_OBJECT_CLASS, "Unknown");

            String type = cryptoObject instanceof PemObject //
                    ? ((PemObject) cryptoObject).getType() //
                    : cryptoObject.getClass().getSimpleName();
            xhtml.element("p", getString("CryptoObjectParser.UnknownObjectType", type));
        }
    }

    /**
     * Sets the object class metadata and writes it as the header of the preview.
     */
    private void startObject(Class<?> objectClass, XHTMLContentHandler xhtml, Metadata metadata) throws SAXException {
        metadata.set(META_OBJECT_CLASS, objectClass.getSimpleName());
        xhtml.element("h3", objectClass.getSimpleName());
    }

    private void addEmbbeddedObject(PemObject pemObject, int index, EmbeddedDocumentExtractor extractor) throws SAXException, IOException {

        String name = String.format("pem-object-%d-[%s].pem", index, pemObject.getType());

        ByteArrayOutputStream byteStream = new ByteArrayOutputStream();
        try (PemWriter writer = new PemWriter(new OutputStreamWriter(byteStream, StandardCharsets.UTF_8))) {
            writer.writeObject(pemObject);
        }

        addEmbbeddedObject(byteStream.toByteArray(), name, extractor);
    }

    private void addEmbbeddedObject(byte[] data, String name, EmbeddedDocumentExtractor extractor) throws SAXException, IOException {

        addEmbbeddedObject(new ByteArrayInputStream(data), name, extractor);
    }

    private void addEmbbeddedObject(InputStream stream, String name, EmbeddedDocumentExtractor extractor) throws SAXException, IOException {

        Metadata metadata = new Metadata();
        metadata.add(TikaCoreProperties.RESOURCE_NAME_KEY, name);

        extractor.parseEmbedded(stream, new DefaultHandler(), metadata, true);
    }

    private void processContentInfo(ContentInfo ci, XHTMLContentHandler xhtml, Metadata metadata, ParseContext context)
            throws SAXException, IOException {

        startObject(ContentInfo.class, xhtml, metadata);

        String typeString = OID_TO_NAME.getOrDefault(ci.getContentType(), ci.getContentType().getId());

        metadata.set(META_CMS_PREFIX + "contentType", typeString);

        HtmlTableWriter table = new HtmlTableWriter(xhtml);

        table.startTable();
        table.addRow(true, getString("CryptoObjectParser.CMS.ContentType"), typeString + " (" + ci.getContentType().getId() + ")");

        try {

            if (ci.getContentType().equals(CMSObjectIdentifiers.signedData)) {

                processCmsSignedData(ci, xhtml, metadata, context);

            } else if (ci.getContentType().equals(CMSObjectIdentifiers.envelopedData)) {

                processCmsEnvelopedData(ci, xhtml, metadata, context);

            } else if (ci.getContentType().equals(CMSObjectIdentifiers.signedAndEnvelopedData)) {

                processCmsSignedAndEnvelopedData(ci, xhtml, metadata, context);

            } else if (ci.getContentType().equals(CMSObjectIdentifiers.authenticatedData)) {

                processCmsAuthenticatedData(ci, xhtml, metadata, context);

            } else if (ci.getContentType().equals(CMSObjectIdentifiers.authEnvelopedData)) {
                // not implemented
            } else if (ci.getContentType().equals(CMSObjectIdentifiers.digestedData)) {
                // not implemented
            } else if (ci.getContentType().equals(CMSObjectIdentifiers.compressedData)) {
                // not implemented
            }
        } catch (CMSException e) {
            logger.warn("Error processing CMS encoded data", e);
        }
        table.endTable();

        dumpObjectAsString(ci, xhtml);
    }

    /**
     * SignedAndEnvelopedData is an obsolete PKCS#7 v1.5 type, not supported by BouncyCastle CMS classes. So its
     * certificates are extracted directly from the ASN.1 structure.
     *
     * <pre>
     * SignedAndEnvelopedData ::= SEQUENCE {
     *   version Version,
     *   recipientInfos RecipientInfos,
     *   digestAlgorithms DigestAlgorithmIdentifiers,
     *   encryptedContentInfo EncryptedContentInfo,
     *   certificates [0] IMPLICIT ExtendedCertificatesAndCertificates OPTIONAL,
     *   crls [1] IMPLICIT CertificateRevocationLists OPTIONAL,
     *   signerInfos SignerInfos }
     * </pre>
     */
    private void processCmsSignedAndEnvelopedData(ContentInfo ci, XHTMLContentHandler xhtml, Metadata metadata, ParseContext context)
            throws SAXException, IOException {

        EmbeddedDocumentExtractor extractor = createdEmbeddedDocumentExtractor(context);

        int index = 0;
        for (ASN1Encodable element : ASN1Sequence.getInstance(ci.getContent())) {
            if (!(element instanceof ASN1TaggedObject) || ((ASN1TaggedObject) element).getTagNo() != 0) {
                continue;
            }
            for (ASN1Encodable certElement : ASN1Set.getInstance((ASN1TaggedObject) element, false)) {
                try {
                    X509CertificateHolder cert = new X509CertificateHolder(Certificate.getInstance(certElement));
                    String name = String.format("certificate-%d-[%s].crt", index++, nameToString(cert.getSubject()));
                    addEmbbeddedObject(cert.getEncoded(), name, extractor);
                } catch (IllegalArgumentException e) {
                    // extended certificates are not supported
                    logger.warn("Error extracting certificate from SignedAndEnvelopedData: " + e);
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private void processCmsEnvelopedData(ContentInfo ci, XHTMLContentHandler xhtml, Metadata metadata, ParseContext context)
            throws CMSException, SAXException, IOException {
        CMSEnvelopedData cms = new CMSEnvelopedData(ci);

        // process RecipientInfos
        xhtml.startElement("tr");
        xhtml.element("th", getString("CryptoObjectParser.CMS.Recipients"));
        xhtml.startElement("td");
        xhtml.startElement("ul");
        for (RecipientInformation ri : cms.getRecipientInfos()) {
            xhtml.startElement("li");
            RecipientId riId = ri.getRID();
            String type = StringUtils.firstNonBlank(RECEIPIENT_ID_TO_NAME.get(riId.getType()), "type-" + riId.getType());
            xhtml.element("b", type);
            if (riId instanceof PKIXRecipientId) {
                PKIXRecipientId pkixriId = (PKIXRecipientId) riId;
                // the recipient is identified by issuer and serial number or by subject key identifier
                if (pkixriId.getIssuer() != null) {
                    String issuerAndSerialNumber = String.format("Issuer=[%s], SerialNumber=[%s]", pkixriId.getIssuer(), pkixriId.getSerialNumber());
                    metadata.add(META_CMS_PREFIX + type + ":issuerAndSerialNumber", issuerAndSerialNumber);
                    xhtml.characters(": " + issuerAndSerialNumber);
                } else if (pkixriId.getSubjectKeyIdentifier() != null) {
                    String subjectKeyIdentifier = Hex.toHexString(pkixriId.getSubjectKeyIdentifier());
                    metadata.add(META_CMS_PREFIX + type + ":subjectKeyIdentifier", subjectKeyIdentifier);
                    xhtml.characters(": SubjectKeyIdentifier=[" + subjectKeyIdentifier + "]");
                }
            }
            xhtml.endElement("li");
        }
        xhtml.endElement("ul");
        xhtml.endElement("td");
        xhtml.endElement("tr");

        // process OriginatorInfo
        if (cms.getOriginatorInfo() != null) {
            xhtml.startElement("tr");
            xhtml.element("th", getString("CryptoObjectParser.CMS.Originator"));
            xhtml.startElement("td");
            xhtml.startElement("ul");
            EmbeddedDocumentExtractor extractor = createdEmbeddedDocumentExtractor(context);

            Collection<X509CertificateHolder> certs = cms.getOriginatorInfo().getCertificates().getMatches(null);
            int index = 0;
            for (X509CertificateHolder cert : certs) {
                xhtml.element("li", nameToString(cert.getSubject()));
                String name = String.format("originator-%d-[%s].crt", index++, nameToString(cert.getSubject()));
                addEmbbeddedObject(cert.getEncoded(), name, extractor);
            }
            xhtml.endElement("ul");
            xhtml.endElement("td");
            xhtml.endElement("tr");
        }

    }

    @SuppressWarnings("unchecked")
    private void processCmsSignedData(ContentInfo ci, XHTMLContentHandler xhtml, Metadata metadata, ParseContext context)
            throws SAXException, IOException, CMSException {

        CMSSignedData cms = new CMSSignedData(ci);

        EmbeddedDocumentExtractor extractor = createdEmbeddedDocumentExtractor(context);

        // extract CMS certificates
        Collection<X509CertificateHolder> certs = cms.getCertificates().getMatches(null);
        int index = 0;
        for (X509CertificateHolder cert : certs) {
            String name = String.format("certificate-%d-[%s].crt", index++, nameToString(cert.getSubject()));
            addEmbbeddedObject(cert.getEncoded(), name, extractor);
        }

        // extract SignedContent
        CMSTypedData signedContent = cms.getSignedContent();
        if (signedContent != null) {
            try {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                signedContent.write(bytes);
                addEmbbeddedObject(bytes.toByteArray(), "signedContent.dat", extractor);
            } catch (IOException | CMSException e) {
                logger.warn("Error extracting CMSSignedData content", e);
            }
        }

        // identify the signers
        xhtml.startElement("tr");
        xhtml.element("th", getString("CryptoObjectParser.CMS.Signers"));
        xhtml.startElement("td");
        if (cms.getSignerInfos().size() > 0) {

            xhtml.startElement("ul");
            for (SignerInformation signerInfo : cms.getSignerInfos()) {
                Collection<X509CertificateHolder> signersCerts = cms.getCertificates().getMatches(signerInfo.getSID());
                for (X509CertificateHolder cert : signersCerts) {
                    xhtml.element("li", nameToString(cert.getSubject()));
                    metadata.add(META_CMS_PREFIX + "signers", nameToString(cert.getSubject()));
                }
            }
            xhtml.endElement("ul");

        } else {
            xhtml.characters(getString("CryptoObjectParser.CMS.NoSignersFound"));
        }
        xhtml.endElement("td");
        xhtml.endElement("tr");
    }

    private void processCmsAuthenticatedData(ContentInfo ci, XHTMLContentHandler xhtml, Metadata metadata, ParseContext context)
            throws SAXException, IOException {

        // extracts EncapsulatedContentInfo
        EmbeddedDocumentExtractor extractor = createdEmbeddedDocumentExtractor(context);
        AuthenticatedData authData = AuthenticatedData.getInstance(ci.getContent());
        byte[] encapsulatedContentInfo = ASN1OctetString.getInstance(authData.getEncapsulatedContentInfo().getContent()).getOctets();
        addEmbbeddedObject(encapsulatedContentInfo, "encapsulatedContentInfo.dat", extractor);

    }

    private void processCertificate(X509Certificate cert, XHTMLContentHandler xhtml, Metadata metadata, ParseContext context)
            throws SAXException, IOException, TikaException, CertificateEncodingException {

        startObject(X509Certificate.class, xhtml, metadata);

        X509CertificateHolder certHolder = new JcaX509CertificateHolder(cert);
        DateFormat df = createDateFormat();

        // malformed or unsupported public keys must not prevent the certificate from being parsed
        PublicKey publicKey = null;
        try {
            publicKey = cert.getPublicKey();
        } catch (RuntimeException e) {
            logger.warn("Error decoding certificate public key: " + e);
        }
        String pubKeyAlg = publicKey != null //
                ? publicKey.getAlgorithm() //
                : certHolder.getSubjectPublicKeyInfo().getAlgorithm().getAlgorithm().getId();

        String subject = nameToString(certHolder.getSubject());
        String issuer = nameToString(certHolder.getIssuer());

        String subType = "";
        if (publicKey instanceof RSAPublicKey) {
            int moduleBits = ((RSAPublicKey) publicKey).getModulus().bitLength();
            subType = moduleBits + " bits";
            metadata.set(META_CERT_PREFIX + "publicKey:rsaModuleBits", Integer.toString(moduleBits));
        } else if ("EC".equals(pubKeyAlg)) {
            String curve = CertificateUtils.getECCurveName(certHolder);
            subType = curve;
            metadata.set(META_CERT_PREFIX + "publicKey:ecCurve", curve);
        }

        metadata.set(META_CERT_PREFIX + "subject", subject);
        metadata.set(META_CERT_PREFIX + "issuer", issuer);
        metadata.set(META_CERT_PREFIX + "serialNumber", certHolder.getSerialNumber().toString());
        metadata.set(META_CERT_PREFIX + "notBefore", DateUtil.dateToString(certHolder.getNotBefore()));
        metadata.set(META_CERT_PREFIX + "notAfter", DateUtil.dateToString(certHolder.getNotAfter()));
        metadata.set(META_CERT_PREFIX + "publicKey:algorithm", pubKeyAlg);
        metadata.set(META_CERT_PREFIX + "signatureAlgorithm", cert.getSigAlgName());

        HtmlTableWriter table = new HtmlTableWriter(xhtml);

        table.startTable();
        table.addRow(true, getString("CryptoObjectParser.Cert.Subject"), subject);
        table.addRow(true, getString("CryptoObjectParser.Cert.Issuer"), issuer);
        table.addRow(true, getString("CryptoObjectParser.Cert.SerialNumber"), certHolder.getSerialNumber().toString());
        table.addRow(true, getString("CryptoObjectParser.Cert.ValidFrom"), df.format(certHolder.getNotBefore()));
        table.addRow(true, getString("CryptoObjectParser.Cert.ValidTo"), df.format(certHolder.getNotAfter()));
        table.addRow(true, getString("CryptoObjectParser.Cert.PublicKeyAlgorithm"), pubKeyAlg + (StringUtils.isNotBlank(subType) ? " (" + subType + ")" : ""));
        table.addRow(true, getString("CryptoObjectParser.Cert.SignatureAlgorithm"), cert.getSigAlgName());

        // Process Extended Key Usage
        List<String> ekus = CertificateUtils.getExtendedKeyUsageStrings(certHolder);
        if (!ekus.isEmpty()) {
            xhtml.startElement("tr");
            xhtml.element("th", getString("CryptoObjectParser.Cert.ExtendedKeyUsage"));
            xhtml.startElement("td");
            xhtml.startElement("ul");
            for (String eku : ekus) {
                xhtml.element("li", eku);
                metadata.add(META_CERT_PREFIX + "extendedKeyUsage", eku);
            }
            xhtml.endElement("ul");
            xhtml.endElement("td");
            xhtml.endElement("tr");
        }

        // Process Alternative Names
        xhtml.startElement("tr");
        xhtml.element("th", getString("CryptoObjectParser.Cert.AlternativeNames"));
        xhtml.startElement("td");
        processAlternativeNames(cert, xhtml, metadata);
        xhtml.endElement("td");
        xhtml.endElement("tr");

        table.endTable();

        xhtml.startElement("br");
        xhtml.endElement("br");

        dumpObjectAsString(cert, xhtml);
    }

    /**
     * @return the name of the algorithm or its OID if the name is not known
     */
    private static String getAlgorithmName(ASN1ObjectIdentifier oid) {
        return ALGORITHM_NAME_FINDER.hasAlgorithmName(oid) ? ALGORITHM_NAME_FINDER.getAlgorithmName(oid) : oid.getId();
    }

    /**
     * @return the name as string or null if it is malformed (e.g. invalid string encoding)
     */
    private static String nameToString(X500Name name) {
        try {
            return name.toString();
        } catch (RuntimeException e) {
            logger.warn("Error decoding X.500 name: " + e);
            return null;
        }
    }

    private void processAlternativeNames(X509Certificate cert, XHTMLContentHandler xhtml, Metadata metadata) throws SAXException {
        try {
            Collection<?> alternativeNames = JcaX509ExtensionUtils.getSubjectAlternativeNames(cert);

            if (alternativeNames.isEmpty()) {
                xhtml.element("em", getString("CryptoObjectParser.Cert.NoAlternativeNamesFound"));
            } else {
                xhtml.startElement("ol");
                for (Object object : alternativeNames) {
                    xhtml.startElement("li");
                    String altName = processAlternativeNameValue(((List<?>) object));
                    xhtml.characters(altName != null ? altName : "---");
                    xhtml.endElement("li");
                    if (altName != null) {
                        metadata.add(META_CERT_PREFIX + "alternativeNames", altName);
                    }
                }
                xhtml.endElement("ol");
            }
        } catch (CertificateParsingException e) {
            xhtml.characters(getString("CryptoObjectParser.Cert.ErrorAlternativeNames", String.valueOf(e.getMessage())));
        }
    }

    private String processAlternativeNameValue(List<?> alternativeName) {

        if (alternativeName.size() != 2) {
            return null;
        }

        Object value = alternativeName.get(1);
        if (value instanceof byte[]) {
            try {
                X509OtherName otherName = X509OtherName.fromByteArray((byte[]) value);
                if (otherName.isICPBrasil()) {
                    String fieldValue;
                    if (otherName.hasPessoaFisicaData()) {
                        Map<PessoaFisicaField, String> data = otherName.getPessoaFisicaData();
                        fieldValue = data.entrySet().stream().map(e -> {
                            String entryValue = StringUtils.firstNonBlank(e.getValue(), getString("CryptoObjectParser.NotDefined"));
                            return "[" + getString("ICPBrasil.OtherName.PessoaFisica." + e.getKey()) + ": " + entryValue + "]";
                        }).collect(Collectors.joining(", "));

                    } else {
                        fieldValue = StringUtils.firstNonBlank(otherName.getDecodedValue(), getString("CryptoObjectParser.NotDefined"));
                    }
                    String fieldName = getOrDefault("ICPBrasil.OtherName." + otherName.getTypeID(), "");
                    return String.format("(%s) %s: %s", otherName.getTypeID(), fieldName, fieldValue);
                } else {
                    return ASN1Dump.dumpAsString(otherName, true);
                }
            } catch (Exception e) {
                return Hex.toHexString((byte[]) value);
            }
        } else if (value != null) {
            return value.toString();
        }

        return null;
    }

    private void processCRL(X509CRL crl, XHTMLContentHandler xhtml, Metadata metadata, ParseContext context)
            throws SAXException, CRLException, IOException {

        startObject(X509CRL.class, xhtml, metadata);

        X509CRLHolder crlHolder = new X509CRLHolder(crl.getEncoded());
        DateFormat df = createDateFormat();

        metadata.set(META_CRL_PREFIX + "issuer", crlHolder.getIssuer().toString());
        metadata.set(META_CRL_PREFIX + "thisUpdate", DateUtil.dateToString(crlHolder.getThisUpdate()));
        // nextUpdate is optional
        Date nextUpdate = crlHolder.getNextUpdate();
        if (nextUpdate != null) {
            metadata.set(META_CRL_PREFIX + "nextUpdate", DateUtil.dateToString(nextUpdate));
        }

        HtmlTableWriter table = new HtmlTableWriter(xhtml);

        table.startTable();
        table.addRow(true, getString("CryptoObjectParser.CRL.Issuer"), crlHolder.getIssuer().toString());
        table.addRow(true, getString("CryptoObjectParser.CRL.ThisUpdate"), df.format(crlHolder.getThisUpdate()));
        table.addRow(true, getString("CryptoObjectParser.CRL.NextUpdate"), nextUpdate != null ? df.format(nextUpdate) : getString("CryptoObjectParser.NotDefined"));
        table.endTable();

        xhtml.startElement("br");
        xhtml.endElement("br");

        dumpObjectAsString(crl, xhtml);
    }

    private void processTrustedCertificateBlock(X509TrustedCertificateBlock block, XHTMLContentHandler xhtml, Metadata metadata, ParseContext context)
            throws SAXException, IOException {

        startObject(X509TrustedCertificateBlock.class, xhtml, metadata);

        EmbeddedDocumentExtractor extractor = createdEmbeddedDocumentExtractor(context);
        addEmbbeddedObject(block.getCertificateHolder().getEncoded(), "certificate.crt", extractor);
    }

    private void processCSR(PKCS10CertificationRequest csr, XHTMLContentHandler xhtml, Metadata metadata, ParseContext context) throws SAXException {

        startObject(PKCS10CertificationRequest.class, xhtml, metadata);

        String subject = nameToString(csr.getSubject());
        String signatureAlgorithm = getAlgorithmName(csr.getSignatureAlgorithm().getAlgorithm());
        String publicKeyAlgorithm = getAlgorithmName(csr.getSubjectPublicKeyInfo().getAlgorithm().getAlgorithm());

        metadata.set(META_CSR_PREFIX + "subject", subject);
        metadata.set(META_CSR_PREFIX + "signatureAlgorithm", signatureAlgorithm);
        metadata.set(META_CSR_PREFIX + "publicKeyAlgorithm", publicKeyAlgorithm);

        HtmlTableWriter table = new HtmlTableWriter(xhtml);

        table.startTable();
        table.addRow(true, getString("CryptoObjectParser.CSR.Subject"), subject);
        table.addRow(true, getString("CryptoObjectParser.CSR.SignatureAlgorithm"), signatureAlgorithm);
        table.addRow(true, getString("CryptoObjectParser.CSR.PublicKeyAlgorithm"), publicKeyAlgorithm);
        table.endTable();

        dumpObjectAsString(csr.toASN1Structure(), xhtml);
    }

    private void processPrivateKey(PrivateKey key, XHTMLContentHandler xhtml, Metadata metadata, ParseContext context) throws SAXException {

        startObject(PrivateKey.class, xhtml, metadata);

        metadata.set(META_KEY_PREFIX + "algorithm", key.getAlgorithm());
        metadata.set(META_KEY_PREFIX + "format", key.getFormat());

        xhtml.element("h4", key.getAlgorithm() + " (" + key.getFormat() + ")");

        dumpObjectAsString(key, xhtml);
    }

    private void processPublicKey(PublicKey key, XHTMLContentHandler xhtml, Metadata metadata, ParseContext context) throws SAXException {

        startObject(PublicKey.class, xhtml, metadata);

        metadata.set(META_KEY_PREFIX + "algorithm", key.getAlgorithm());
        metadata.set(META_KEY_PREFIX + "format", key.getFormat());

        xhtml.element("h4", key.getAlgorithm() + " (" + key.getFormat() + ")");

        dumpObjectAsString(key, xhtml);
    }

    private void processPEMKeyPair(PEMKeyPair kp, XHTMLContentHandler xhtml, Metadata metadata, ParseContext context)
            throws SAXException, IOException {

        startObject(PEMKeyPair.class, xhtml, metadata);

        EmbeddedDocumentExtractor extractor = createdEmbeddedDocumentExtractor(context);

        if (kp.getPublicKeyInfo() != null) {
            addEmbbeddedObject(kp.getPublicKeyInfo().getEncoded(), "publicKey.der", extractor);
        }

        if (kp.getPrivateKeyInfo() != null) {
            addEmbbeddedObject(kp.getPrivateKeyInfo().getEncoded(), "privateKey.der", extractor);
        }
    }

    private void processSubjectPublicKeyInfo(SubjectPublicKeyInfo publicKey, XHTMLContentHandler xhtml, Metadata metadata, ParseContext context)
            throws SAXException {

        if (publicKey == null) {
            return;
        }

        startObject(SubjectPublicKeyInfo.class, xhtml, metadata);

        metadata.set(META_KEY_PREFIX + "publicKeyAlgorithm", publicKey.getAlgorithm().getAlgorithm().getId());

        dumpObjectAsString(publicKey, xhtml);
    }

    private void processPrivateKeyInfo(PrivateKeyInfo privateKey, XHTMLContentHandler xhtml, Metadata metadata, ParseContext context)
            throws SAXException {

        startObject(PrivateKeyInfo.class, xhtml, metadata);

        metadata.set(META_KEY_PREFIX + "algorithm", privateKey.getPrivateKeyAlgorithm().getAlgorithm().getId());
        metadata.set(META_KEY_PREFIX + "keyLength", Integer.toString(privateKey.getPrivateKeyLength()));

        dumpObjectAsString(privateKey, xhtml);
    }

    private void processEncryptedPrivateKeyInfo(EncryptedPrivateKeyInfo epki, XHTMLContentHandler xhtml, Metadata metadata, ParseContext context)
            throws SAXException {

        startObject(EncryptedPrivateKeyInfo.class, xhtml, metadata);

        metadata.set(META_KEY_PREFIX + "algorithm", epki.getEncryptionAlgorithm().getAlgorithm().getId());

        xhtml.element("p", getString("CryptoObjectParser.EncryptedPrivateKey"));

        dumpObjectAsString(epki, xhtml);
    }

    private void processPKCS8EncryptedPrivateKeyInfo(PKCS8EncryptedPrivateKeyInfo ekpi, XHTMLContentHandler xhtml, Metadata metadata,
            ParseContext context) throws SAXException {

        processEncryptedPrivateKeyInfo(ekpi.toASN1Structure(), xhtml, metadata, context);

        metadata.set(META_OBJECT_CLASS, PKCS8EncryptedPrivateKeyInfo.class.getSimpleName());
    }

    private void processECParameters(X9ECParameters obj, XHTMLContentHandler xhtml, Metadata metadata, ParseContext context) throws SAXException {

        startObject(X9ECParameters.class, xhtml, metadata);

        dumpObjectAsString(obj, xhtml);
    }

    private void processAttributeCertificateHolder(X509AttributeCertificateHolder obj, Metadata metadata, XHTMLContentHandler xhtml,
            ParseContext context) throws SAXException {

        startObject(X509AttributeCertificateHolder.class, xhtml, metadata);

        dumpObjectAsString(obj.toASN1Structure(), xhtml);
    }

    private void processASN1ObjectIdentifier(ASN1ObjectIdentifier obj, XHTMLContentHandler xhtml, Metadata metadata, ParseContext context)
            throws SAXException {

        startObject(ASN1ObjectIdentifier.class, xhtml, metadata);

        metadata.set(META_PREFIX + "oid", obj.getId());

        dumpObjectAsString(obj, xhtml);
    }

    private void processEncryptedKeyPair(PEMEncryptedKeyPair obj, XHTMLContentHandler xhtml, Metadata metadata, ParseContext context)
            throws SAXException {

        startObject(PEMEncryptedKeyPair.class, xhtml, metadata);

        metadata.set(META_KEY_PREFIX + "decryptionAlgorithm", obj.getDekAlgName());

        HtmlTableWriter table = new HtmlTableWriter(xhtml);

        table.startTable();
        table.addRow(true, getString("CryptoObjectParser.EncryptedKeyPair.DecryptionAlgorithm"), obj.getDekAlgName());
        table.endTable();
    }

    private void dumpObjectAsString(ASN1Encodable obj, XHTMLContentHandler xhtml) throws SAXException {

        String objectString;
        try {
            objectString = ASN1Dump.dumpAsString(obj, true);
        } catch (Exception e) {
            logger.warn("Error encoding ASN1 object to String: " + e);
            objectString = getString("CryptoObjectParser.ErrorEncodingString");
        }
        xhtml.element("pre", objectString);
    }

    private void dumpObjectAsString(Object obj, XHTMLContentHandler xhtml) throws SAXException {

        String objectString;
        try {
            objectString = obj.toString();
        } catch (Exception e) {
            logger.warn("Error encoding object to String: " + e);
            objectString = getString("CryptoObjectParser.ErrorEncodingString");
        }
        xhtml.element("pre", objectString);
    }

}
