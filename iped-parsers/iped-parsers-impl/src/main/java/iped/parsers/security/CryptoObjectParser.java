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
import java.security.Key;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.cert.CRLException;
import java.security.cert.CertificateEncodingException;
import java.security.cert.CertificateParsingException;
import java.security.cert.X509CRL;
import java.security.cert.X509CRLEntry;
import java.security.cert.X509Certificate;
import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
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
import org.bouncycastle.asn1.cms.Attribute;
import org.bouncycastle.asn1.cms.AttributeTable;
import org.bouncycastle.asn1.cms.AuthenticatedData;
import org.bouncycastle.asn1.cms.CMSAttributes;
import org.bouncycastle.asn1.cms.CMSObjectIdentifiers;
import org.bouncycastle.asn1.cms.ContentInfo;
import org.bouncycastle.asn1.cms.Time;
import org.bouncycastle.asn1.pkcs.EncryptedData;
import org.bouncycastle.asn1.pkcs.EncryptedPrivateKeyInfo;
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers;
import org.bouncycastle.asn1.pkcs.Pfx;
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo;
import org.bouncycastle.asn1.util.ASN1Dump;
import org.bouncycastle.asn1.x500.RDN;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x500.style.BCStyle;
import org.bouncycastle.asn1.x500.style.IETFUtils;
import org.bouncycastle.asn1.x509.AuthorityKeyIdentifier;
import org.bouncycastle.asn1.x509.CRLNumber;
import org.bouncycastle.asn1.x509.Certificate;
import org.apache.tika.config.Field;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.Extensions;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.SubjectKeyIdentifier;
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
import org.bouncycastle.cms.SignerId;
import org.bouncycastle.cms.SignerInformation;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.openssl.PEMEncryptedKeyPair;
import org.bouncycastle.openssl.PEMKeyPair;
import org.bouncycastle.openssl.X509TrustedCertificateBlock;
import org.bouncycastle.openssl.jcajce.JcaPEMKeyConverter;
import org.bouncycastle.pkcs.PKCS10CertificationRequest;
import org.bouncycastle.pkcs.PKCS12PfxPdu;
import org.bouncycastle.pkcs.PKCS12SafeBag;
import org.bouncycastle.pkcs.PKCS12SafeBagFactory;
import org.bouncycastle.pkcs.PKCS8EncryptedPrivateKeyInfo;
import org.bouncycastle.pkcs.jcajce.JcePKCSPBEInputDecryptorProviderBuilder;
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

    /**
     * Passwords tried to open the encrypted content of PKCS#12 containers, most common first: an empty password and the
     * default password of Java keystores and truststores.
     */
    private static final char[][] CONTAINER_PASSWORDS = { {}, "changeit".toCharArray() };

    /**
     * If the certificates and keys of Java and Bouncy Castle keystores are extracted as subitems. It can be disabled to
     * avoid extracting the many certificates of truststores like cacerts.
     */
    private boolean expandKeystores = true;

    @Field
    public void setExpandKeystores(boolean value) {
        this.expandKeystores = value;
    }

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
            CryptoObjectMimeTypes.PKCS8_ENCRYPTED_TYPE, //
            KeystoreParser.PKCS12_MIME, //
            KeystoreDecoder.JKS_MIME, //
            KeystoreDecoder.JCEKS_MIME, //
            KeystoreDecoder.BKS_MIME //
    );

    /**
     * Maximum number of characters of the raw dump of an object written to the preview.
     */
    private static final int MAX_DUMP_LENGTH = 64 * 1024;

    /**
     * Raw dumps larger than this number of characters are written collapsed in the preview.
     */
    private static final int COLLAPSE_DUMP_LENGTH = 16 * 1024;

    private static final String SIGNED_CONTENT_NAME = "signedContent.dat";

    /**
     * Maximum number of revoked certificates of a CRL listed in the preview.
     */
    private static final int MAX_REVOKED_ROWS = 1000;

    public static final String META_PREFIX = "crypto:";
    private static final String META_CERT_PREFIX = META_PREFIX + "certificate:";
    private static final String META_CRL_PREFIX = META_PREFIX + "crl:";
    private static final String META_CSR_PREFIX = META_PREFIX + "csr:";
    private static final String META_KEY_PREFIX = META_PREFIX + "key:";
    private static final String META_CMS_PREFIX = META_PREFIX + "cms:";
    private static final String META_ICP_PREFIX = META_PREFIX + "icpBrasil:";
    private static final String META_PKCS12_PREFIX = META_PREFIX + "pkcs12:";
    private static final String META_KEYSTORE_PREFIX = META_PREFIX + "keystore:";

    /**
     * Type of the parsed object. See TYPE_* constants.
     */
    public static final String META_OBJECT_TYPE = META_PREFIX + "object:type";

    /**
     * Identifier of the public key of the object, set in certificates, certificate requests and keys. Objects with the same
     * value share the same key pair. See {@link CertificateUtils#getPublicKeyId(SubjectPublicKeyInfo)}.
     */
    public static final String META_PUBLIC_KEY_ID = META_PREFIX + "publicKeyId";

    public static final String TYPE_CERTIFICATE = "certificate";
    public static final String TYPE_ATTRIBUTE_CERTIFICATE = "attributeCertificate";
    public static final String TYPE_TRUSTED_CERTIFICATE = "trustedCertificate";
    public static final String TYPE_CRL = "crl";
    public static final String TYPE_CSR = "csr";
    public static final String TYPE_CMS = "cms";
    public static final String TYPE_PRIVATE_KEY = "privateKey";
    public static final String TYPE_PUBLIC_KEY = "publicKey";
    public static final String TYPE_KEY_PAIR = "keyPair";
    public static final String TYPE_ENCRYPTED_PRIVATE_KEY = "encryptedPrivateKey";
    public static final String TYPE_ENCRYPTED_KEY_PAIR = "encryptedKeyPair";
    public static final String TYPE_EC_PARAMETERS = "ecParameters";
    public static final String TYPE_OID = "oid";
    public static final String TYPE_PKCS12 = "pkcs12";
    public static final String TYPE_KEYSTORE = "keystore";
    public static final String TYPE_PEM_BUNDLE = "pemBundle";
    public static final String TYPE_UNKNOWN = "unknown";

    public static final Map<ASN1ObjectIdentifier, String> OID_TO_NAME = new HashMap<>();
    public static final Map<Integer, String> RECEIPIENT_ID_TO_NAME = new HashMap<>();

    // metadata names of the ICP-Brasil OtherName fields with a single value
    private static final Map<String, String> ICP_OID_TO_META = new HashMap<>();

    // metadata names of the fields of the ICP-Brasil natural person data
    private static final Map<PessoaFisicaField, String> ICP_FIELD_TO_META = new HashMap<>();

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

        ICP_OID_TO_META.put(X509OtherName.OID_RESPONSAVEL_NOME, "responsible:name");
        ICP_OID_TO_META.put(X509OtherName.OID_CNPJ, "cnpj");
        ICP_OID_TO_META.put("2.16.76.1.3.5", "voterRegistration");
        ICP_OID_TO_META.put("2.16.76.1.3.6", "cei");
        ICP_OID_TO_META.put("2.16.76.1.3.7", "cei");
        ICP_OID_TO_META.put("2.16.76.1.3.8", "companyName");

        ICP_FIELD_TO_META.put(PessoaFisicaField.BIRTH_DATE, "birthDate");
        ICP_FIELD_TO_META.put(PessoaFisicaField.CPF, "cpf");
        ICP_FIELD_TO_META.put(PessoaFisicaField.PIS_PASEP, "pisPasep");
        ICP_FIELD_TO_META.put(PessoaFisicaField.RG_NUMBER, "rgNumber");
        ICP_FIELD_TO_META.put(PessoaFisicaField.RG_ISSUER, "rgIssuer");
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

        // Java and Bouncy Castle keystores are neither PEM nor ASN.1 objects
        Object result = KeystoreDecoder.decode(bytes);
        if (result == null && PemUtils.isPossiblyPem(bytesStream, metadata)) {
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
                "table {border-collapse: collapse; margin-bottom: 15px} " + //
                        "table, td, th {border: 1px solid black; padding: 5px} " + //
                        "pre { padding: 10px 15px; border: 2px solid black; background-color: #EEE} " + //
                        "ol, ul {margin: 2px; padding-left: 25px } " + //
                        "th {text-align:left; min-width: 150px; background-color: #CCC} " + //
                        "summary {cursor: pointer; font-weight: bold; margin: 10px 0} " + //
                        "details {margin-bottom: 15px} " //
        );

        try {
            if (result != null) {
                if (result instanceof List) {
                    processObjectsList((List<?>) result, xhtml, metadata, context);
                } else {
                    processObject(result, xhtml, metadata, context);
                }
            } else {
                // detected as a crypto object by its name or header, but it could not be decoded
                metadata.set(META_OBJECT_TYPE, TYPE_UNKNOWN);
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

        startObject(TYPE_PEM_BUNDLE, xhtml, metadata);

        if (list.isEmpty()) {
            xhtml.element("p", getString("CryptoObjectParser.NoObjectsInList"));
        } else {
            EmbeddedDocumentExtractor extractor = createdEmbeddedDocumentExtractor(context);
            int index = 0;
            // lists the type of each object, which are extracted as subitems
            xhtml.startElement("ol");
            for (Object object : list) {
                if (object instanceof PemObject) {
                    PemObject pemObject = (PemObject) object;
                    addEmbbeddedObject(pemObject, index++, extractor);
                    xhtml.element("li", pemObject.getType());
                } else {
                    logger.warn("Unexpected object in the list: " + object.getClass());
                }
            }
            xhtml.endElement("ol");
        }
    }

    protected void processObject(Object cryptoObject, XHTMLContentHandler xhtml, Metadata metadata, ParseContext context)
            throws TikaException, SAXException, IOException, GeneralSecurityException {

        if (cryptoObject instanceof KeystoreDecoder.Keystore) {
            processKeystore((KeystoreDecoder.Keystore) cryptoObject, xhtml, metadata, context);

        } else if (cryptoObject instanceof X509Certificate) {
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
            processEncryptedPrivateKeyInfo(((PKCS8EncryptedPrivateKeyInfo) cryptoObject).toASN1Structure(), xhtml, metadata, context);

        } else if (cryptoObject instanceof PEMEncryptedKeyPair) {
            processEncryptedKeyPair((PEMEncryptedKeyPair) cryptoObject, xhtml, metadata, context);

        } else if (cryptoObject instanceof X9ECParameters) {
            processECParameters((X9ECParameters) cryptoObject, xhtml, metadata, context);

        } else if (cryptoObject instanceof ASN1ObjectIdentifier) {
            processASN1ObjectIdentifier((ASN1ObjectIdentifier) cryptoObject, xhtml, metadata, context);

        } else if (cryptoObject instanceof X509TrustedCertificateBlock) {
            processTrustedCertificateBlock((X509TrustedCertificateBlock) cryptoObject, xhtml, metadata, context);

        } else if (cryptoObject instanceof Pfx) {
            processPfx((Pfx) cryptoObject, xhtml, metadata, context);

        } else {
            startObject(TYPE_UNKNOWN, xhtml, metadata);

            String type = cryptoObject instanceof PemObject //
                    ? ((PemObject) cryptoObject).getType() //
                    : cryptoObject.getClass().getSimpleName();
            xhtml.element("p", getString("CryptoObjectParser.UnknownObjectType", type));
        }
    }

    /**
     * Sets the object type metadata and writes its localized name as the header of the preview.
     */
    private void startObject(String type, XHTMLContentHandler xhtml, Metadata metadata) throws SAXException {
        metadata.set(META_OBJECT_TYPE, type);
        xhtml.element("h3", getString("CryptoObjectParser.Type." + type));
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

        Metadata metadata = new Metadata();
        metadata.add(TikaCoreProperties.RESOURCE_NAME_KEY, name);

        extractor.parseEmbedded(new ByteArrayInputStream(data), new DefaultHandler(), metadata, true);
    }

    /**
     * Writes a row with a list of values, if the list is not empty.
     */
    private void writeListRow(HtmlTableWriter table, XHTMLContentHandler xhtml, String header, Collection<String> values) throws SAXException {
        if (values.isEmpty()) {
            return;
        }
        table.startRow(header);
        xhtml.startElement("ul");
        for (String value : values) {
            xhtml.element("li", value);
        }
        xhtml.endElement("ul");
        table.endRow();
    }

    private static String yesNo(boolean value) {
        return getString(value ? "CryptoObjectParser.Yes" : "CryptoObjectParser.No");
    }

    /**
     * @return the value returned by the supplier, or null if it fails because of malformed data
     */
    private static <T> T safe(Supplier<T> supplier) {
        try {
            return supplier.get();
        } catch (RuntimeException e) {
            logger.debug("Error decoding value: " + e);
            return null;
        }
    }

    private static String toHex(java.math.BigInteger value) {
        return value != null ? value.toString(16).toUpperCase() : null;
    }

    private void processContentInfo(ContentInfo ci, XHTMLContentHandler xhtml, Metadata metadata, ParseContext context)
            throws SAXException, IOException {

        startObject(TYPE_CMS, xhtml, metadata);

        String typeString = OID_TO_NAME.getOrDefault(ci.getContentType(), ci.getContentType().getId());

        metadata.set(META_CMS_PREFIX + "contentType", typeString);

        HtmlTableWriter table = new HtmlTableWriter(xhtml);

        table.startTable();
        table.addRow(true, getString("CryptoObjectParser.CMS.ContentType"), typeString + " (" + ci.getContentType().getId() + ")");

        CMSSignedData signedData = null;
        try {

            if (ci.getContentType().equals(CMSObjectIdentifiers.signedData)) {

                signedData = new CMSSignedData(ci);
                processCmsSignedData(signedData, table, xhtml, metadata, context);

            } else if (ci.getContentType().equals(CMSObjectIdentifiers.envelopedData)) {

                processCmsEnvelopedData(ci, table, xhtml, metadata, context);

            } else if (ci.getContentType().equals(CMSObjectIdentifiers.signedAndEnvelopedData)) {

                processCmsSignedAndEnvelopedData(ci, table, xhtml, metadata, context);

            } else if (ci.getContentType().equals(CMSObjectIdentifiers.authenticatedData)) {

                processCmsAuthenticatedData(ci, table, xhtml, metadata, context);

            } else if (ci.getContentType().equals(CMSObjectIdentifiers.authEnvelopedData)) {
                // not implemented
            } else if (ci.getContentType().equals(CMSObjectIdentifiers.digestedData)) {
                // not implemented
            } else if (ci.getContentType().equals(CMSObjectIdentifiers.compressedData)) {
                // not implemented
            }
        } catch (CMSException | RuntimeException e) {
            signedData = null;
            logger.warn("Error processing CMS encoded data", e);
        }
        table.endTable();

        if (signedData != null) {
            try {
                processCmsSigners(signedData, xhtml, metadata);
            } catch (RuntimeException e) {
                logger.warn("Error processing CMS signers", e);
            }
        }

        writeDump(dumpAsString(ci), xhtml, true);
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
    private void processCmsSignedAndEnvelopedData(ContentInfo ci, HtmlTableWriter table, XHTMLContentHandler xhtml, Metadata metadata,
            ParseContext context) throws SAXException, IOException {

        EmbeddedDocumentExtractor extractor = createdEmbeddedDocumentExtractor(context);

        List<String> certNames = new ArrayList<>();
        int index = 0;
        for (ASN1Encodable element : ASN1Sequence.getInstance(ci.getContent())) {
            if (!(element instanceof ASN1TaggedObject) || ((ASN1TaggedObject) element).getTagNo() != 0) {
                continue;
            }
            for (ASN1Encodable certElement : ASN1Set.getInstance((ASN1TaggedObject) element, false)) {
                try {
                    X509CertificateHolder cert = new X509CertificateHolder(Certificate.getInstance(certElement));
                    index = addEmbeddedCertificate(cert, "certificate", index, certNames, extractor);
                } catch (IllegalArgumentException e) {
                    // extended certificates are not supported
                    logger.warn("Error extracting certificate from SignedAndEnvelopedData: " + e);
                }
            }
        }
        writeListRow(table, xhtml, getString("CryptoObjectParser.CMS.Certificates"), certNames);
    }

    /**
     * Extracts the certificate as a subitem and adds its subject to the list of extracted items.
     *
     * @return the index for the next certificate
     */
    private int addEmbeddedCertificate(X509CertificateHolder cert, String prefix, int index, List<String> extractedItems,
            EmbeddedDocumentExtractor extractor) throws SAXException, IOException {

        String subject = nameToString(cert.getSubject());
        String name = String.format("%s-%d-[%s].crt", prefix, index, subject);
        addEmbbeddedObject(cert.getEncoded(), name, extractor);
        extractedItems.add(subject != null ? subject : name);
        return index + 1;
    }

    @SuppressWarnings("unchecked")
    private void processCmsEnvelopedData(ContentInfo ci, HtmlTableWriter table, XHTMLContentHandler xhtml, Metadata metadata, ParseContext context)
            throws CMSException, SAXException, IOException {

        CMSEnvelopedData cms = new CMSEnvelopedData(ci);

        String encryptionAlgorithm = safe(() -> CertificateUtils.getAlgorithmName(new ASN1ObjectIdentifier(cms.getEncryptionAlgOID())));
        metadata.set(META_CMS_PREFIX + "encryptionAlgorithm", encryptionAlgorithm);
        table.addOptionalRow(getString("CryptoObjectParser.CMS.EncryptionAlgorithm"), encryptionAlgorithm);

        // process RecipientInfos
        List<String> recipients = new ArrayList<>();
        for (RecipientInformation ri : cms.getRecipientInfos()) {
            RecipientId riId = ri.getRID();
            String type = StringUtils.firstNonBlank(RECEIPIENT_ID_TO_NAME.get(riId.getType()), "type-" + riId.getType());
            metadata.add(META_CMS_PREFIX + "recipient:type", type);
            String recipient = type;
            if (riId instanceof PKIXRecipientId) {
                PKIXRecipientId pkixriId = (PKIXRecipientId) riId;
                // the recipient is identified by issuer and serial number or by subject key identifier
                if (pkixriId.getIssuer() != null) {
                    String issuer = nameToString(pkixriId.getIssuer());
                    String serialNumber = toHex(pkixriId.getSerialNumber());
                    metadata.add(META_CMS_PREFIX + "recipient:issuer", issuer);
                    metadata.add(META_CMS_PREFIX + "recipient:serialNumber", serialNumber);
                    CryptoObjectLinks.linkToCertificate(metadata, CertificateUtils.getNameHash(pkixriId.getIssuer()), serialNumber, null);
                    recipient += String.format(": %s=[%s], %s=[%s]", getString("CryptoObjectParser.Cert.Issuer"), issuer,
                            getString("CryptoObjectParser.Cert.SerialNumber"), serialNumber);
                } else if (pkixriId.getSubjectKeyIdentifier() != null) {
                    String subjectKeyIdentifier = CertificateUtils.toHex(pkixriId.getSubjectKeyIdentifier());
                    metadata.add(META_CMS_PREFIX + "recipient:subjectKeyIdentifier", subjectKeyIdentifier);
                    CryptoObjectLinks.linkToCertificate(metadata, null, null, subjectKeyIdentifier);
                    recipient += String.format(": %s=[%s]", getString("CryptoObjectParser.Cert.SubjectKeyIdentifier"), subjectKeyIdentifier);
                }
            }
            recipients.add(recipient);
        }
        writeListRow(table, xhtml, getString("CryptoObjectParser.CMS.Recipients"), recipients);

        // process OriginatorInfo
        if (cms.getOriginatorInfo() != null) {
            EmbeddedDocumentExtractor extractor = createdEmbeddedDocumentExtractor(context);

            List<String> certNames = new ArrayList<>();
            Collection<X509CertificateHolder> certs = cms.getOriginatorInfo().getCertificates().getMatches(null);
            int index = 0;
            for (X509CertificateHolder cert : certs) {
                index = addEmbeddedCertificate(cert, "originator", index, certNames, extractor);
            }
            writeListRow(table, xhtml, getString("CryptoObjectParser.CMS.Originator"), certNames);
        }
    }

    @SuppressWarnings("unchecked")
    private void processCmsSignedData(CMSSignedData cms, HtmlTableWriter table, XHTMLContentHandler xhtml, Metadata metadata, ParseContext context)
            throws SAXException, IOException {

        EmbeddedDocumentExtractor extractor = createdEmbeddedDocumentExtractor(context);

        // extract CMS certificates
        List<String> certNames = new ArrayList<>();
        Collection<X509CertificateHolder> certs = cms.getCertificates().getMatches(null);
        int index = 0;
        for (X509CertificateHolder cert : certs) {
            index = addEmbeddedCertificate(cert, "certificate", index, certNames, extractor);
        }

        // extract SignedContent
        CMSTypedData signedContent = cms.getSignedContent();
        if (signedContent != null) {
            try {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                signedContent.write(bytes);
                addEmbbeddedObject(bytes.toByteArray(), SIGNED_CONTENT_NAME, extractor);
            } catch (IOException | CMSException e) {
                logger.warn("Error extracting CMSSignedData content", e);
            }
        }
        metadata.set(META_CMS_PREFIX + "detached", Boolean.toString(signedContent == null));

        table.addRow(true, getString("CryptoObjectParser.CMS.Content"), signedContent != null //
                ? getString("CryptoObjectParser.CMS.SignedContent") + " (" + SIGNED_CONTENT_NAME + ")" //
                : getString("CryptoObjectParser.CMS.DetachedContent"));

        writeListRow(table, xhtml, getString("CryptoObjectParser.CMS.Certificates"), certNames);
    }

    @SuppressWarnings("unchecked")
    private void processCmsSigners(CMSSignedData cms, XHTMLContentHandler xhtml, Metadata metadata) throws SAXException {

        xhtml.element("h4", getString("CryptoObjectParser.CMS.Signers"));

        if (cms.getSignerInfos().size() == 0) {
            xhtml.element("p", getString("CryptoObjectParser.CMS.NoSignersFound"));
            return;
        }

        DateFormat df = createDateFormat();
        HtmlTableWriter table = new HtmlTableWriter(xhtml);

        table.startTable();
        table.addHeaderRow(getString("CryptoObjectParser.CMS.Signer"), //
                getString("CryptoObjectParser.CMS.CertificateSerialNumber"), //
                getString("CryptoObjectParser.CMS.SigningTime"), //
                getString("CryptoObjectParser.CMS.DigestAlgorithm"), //
                getString("CryptoObjectParser.CMS.SignatureAlgorithm"));

        for (SignerInformation signerInfo : cms.getSignerInfos()) {

            SignerId sid = signerInfo.getSID();

            // the signer certificate may not be included in the CMS
            String signer = null;
            Collection<X509CertificateHolder> signersCerts = cms.getCertificates().getMatches(sid);
            for (X509CertificateHolder cert : signersCerts) {
                signer = nameToString(cert.getSubject());
                metadata.add(META_CMS_PREFIX + "signers", signer);
            }
            String issuer = sid.getIssuer() != null ? nameToString(sid.getIssuer()) : null;
            String serialNumber = toHex(sid.getSerialNumber());
            if (signer == null) {
                signer = issuer != null //
                        ? getString("CryptoObjectParser.Cert.Issuer") + ": " + issuer //
                        : getString("CryptoObjectParser.NotDefined");
            }

            Date signingTime = safe(() -> getSigningTime(signerInfo));
            String digestAlgorithm = safe(() -> CertificateUtils.getAlgorithmName(new ASN1ObjectIdentifier(signerInfo.getDigestAlgOID())));
            String signatureAlgorithm = safe(() -> CertificateUtils.getAlgorithmName(new ASN1ObjectIdentifier(signerInfo.getEncryptionAlgOID())));

            metadata.add(META_CMS_PREFIX + "signer:issuer", issuer);
            metadata.add(META_CMS_PREFIX + "signer:serialNumber", serialNumber);
            metadata.add(META_CMS_PREFIX + "signer:subjectKeyIdentifier", CertificateUtils.toHex(sid.getSubjectKeyIdentifier()));
            CryptoObjectLinks.linkToCertificate(metadata, CertificateUtils.getNameHash(sid.getIssuer()), serialNumber,
                    CertificateUtils.toHex(sid.getSubjectKeyIdentifier()));
            if (signingTime != null) {
                metadata.add(META_CMS_PREFIX + "signingTime", DateUtil.dateToString(signingTime));
            }
            metadata.add(META_CMS_PREFIX + "digestAlgorithm", digestAlgorithm);
            metadata.add(META_CMS_PREFIX + "signatureAlgorithm", signatureAlgorithm);

            table.addRow(false, signer, serialNumber, signingTime != null ? df.format(signingTime) : null, digestAlgorithm, signatureAlgorithm);
        }
        table.endTable();
    }

    /**
     * @return the time declared by the signer in the signed attributes, or null if not present
     */
    private static Date getSigningTime(SignerInformation signerInfo) {
        AttributeTable signedAttributes = signerInfo.getSignedAttributes();
        if (signedAttributes == null) {
            return null;
        }
        Attribute attribute = signedAttributes.get(CMSAttributes.signingTime);
        if (attribute == null || attribute.getAttrValues().size() == 0) {
            return null;
        }
        return Time.getInstance(attribute.getAttrValues().getObjectAt(0)).getDate();
    }

    private void processCmsAuthenticatedData(ContentInfo ci, HtmlTableWriter table, XHTMLContentHandler xhtml, Metadata metadata, ParseContext context)
            throws SAXException, IOException {

        // extracts EncapsulatedContentInfo
        EmbeddedDocumentExtractor extractor = createdEmbeddedDocumentExtractor(context);
        AuthenticatedData authData = AuthenticatedData.getInstance(ci.getContent());
        byte[] encapsulatedContentInfo = ASN1OctetString.getInstance(authData.getEncapsulatedContentInfo().getContent()).getOctets();
        addEmbbeddedObject(encapsulatedContentInfo, "encapsulatedContentInfo.dat", extractor);

        table.addRow(true, getString("CryptoObjectParser.CMS.Content"), "encapsulatedContentInfo.dat");
    }

    private void processCertificate(X509Certificate cert, XHTMLContentHandler xhtml, Metadata metadata, ParseContext context)
            throws SAXException, IOException, TikaException, CertificateEncodingException {

        startObject(TYPE_CERTIFICATE, xhtml, metadata);

        byte[] encoded = cert.getEncoded();
        X509CertificateHolder certHolder = new JcaX509CertificateHolder(cert);
        SubjectPublicKeyInfo spki = certHolder.getSubjectPublicKeyInfo();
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
                : CertificateUtils.getAlgorithmName(spki.getAlgorithm().getAlgorithm());
        int keySize = publicKey != null ? CertificateUtils.getKeySize(publicKey) : -1;
        String curve = CertificateUtils.getECCurveName(spki.getAlgorithm());
        String publicKeyId = CertificateUtils.getPublicKeyId(spki);

        String subject = nameToString(certHolder.getSubject());
        String issuer = nameToString(certHolder.getIssuer());
        String commonName = getFirstNameValue(certHolder.getSubject(), BCStyle.CN);
        String serialNumber = certHolder.getSerialNumber().toString();
        String serialNumberHex = toHex(certHolder.getSerialNumber());
        String subjectNameHash = CertificateUtils.getNameHash(certHolder.getSubject());
        String issuerNameHash = CertificateUtils.getNameHash(certHolder.getIssuer());
        String sha1 = CertificateUtils.digestHex("SHA-1", encoded);
        String sha256 = CertificateUtils.digestHex("SHA-256", encoded);
        String signatureAlgorithm = safe(() -> cert.getSigAlgName());

        boolean isCA = Boolean.TRUE.equals(safe(() -> cert.getBasicConstraints() >= 0));
        boolean selfSigned = isSelfSigned(cert, publicKey);
        List<String> keyUsages = CertificateUtils.getKeyUsageStrings(safe(() -> cert.getKeyUsage()));
        List<String> extendedKeyUsages = CertificateUtils.getExtendedKeyUsageStrings(certHolder);

        Extensions extensions = certHolder.getExtensions();
        String subjectKeyIdentifier = extensions == null ? null : safe(() -> {
            SubjectKeyIdentifier ski = SubjectKeyIdentifier.fromExtensions(extensions);
            return ski != null ? CertificateUtils.toHex(ski.getKeyIdentifier()) : null;
        });
        String authorityKeyIdentifier = extensions == null ? null : safe(() -> {
            AuthorityKeyIdentifier aki = AuthorityKeyIdentifier.fromExtensions(extensions);
            return aki != null ? CertificateUtils.toHex(aki.getKeyIdentifier()) : null;
        });

        // emails from the subject and from the alternative names
        Set<String> emails = new LinkedHashSet<>();
        String subjectEmail = getFirstNameValue(certHolder.getSubject(), BCStyle.E);
        if (StringUtils.isNotBlank(subjectEmail)) {
            emails.add(subjectEmail);
        }

        // alternative names: ICP-Brasil fields are shown in their own table
        List<String> alternativeNames = new ArrayList<>();
        Map<String, String> icpBrasilData = new LinkedHashMap<>();
        String alternativeNamesError = null;
        try {
            for (Object alternativeName : JcaX509ExtensionUtils.getSubjectAlternativeNames(cert)) {
                processAlternativeName((List<?>) alternativeName, alternativeNames, icpBrasilData, emails, metadata);
            }
        } catch (CertificateParsingException | RuntimeException e) {
            alternativeNamesError = getString("CryptoObjectParser.Cert.ErrorAlternativeNames", String.valueOf(e.getMessage()));
        }

        metadata.set(META_PUBLIC_KEY_ID, publicKeyId);
        metadata.set(META_CERT_PREFIX + "subject", subject);
        metadata.set(META_CERT_PREFIX + "subjectCommonName", commonName);
        metadata.set(META_CERT_PREFIX + "issuer", issuer);
        metadata.set(META_CERT_PREFIX + "serialNumber", serialNumber);
        metadata.set(META_CERT_PREFIX + "serialNumberHex", serialNumberHex);
        metadata.set(META_CERT_PREFIX + "notBefore", DateUtil.dateToString(certHolder.getNotBefore()));
        metadata.set(META_CERT_PREFIX + "notAfter", DateUtil.dateToString(certHolder.getNotAfter()));
        metadata.set(META_CERT_PREFIX + "publicKey:algorithm", pubKeyAlg);
        if (keySize > 0) {
            metadata.set(META_CERT_PREFIX + "publicKey:keySize", Integer.toString(keySize));
        }
        metadata.set(META_CERT_PREFIX + "publicKey:ecCurve", curve);
        metadata.set(META_CERT_PREFIX + "signatureAlgorithm", signatureAlgorithm);
        metadata.set(META_CERT_PREFIX + "fingerprint:sha1", sha1);
        metadata.set(META_CERT_PREFIX + "fingerprint:sha256", sha256);
        metadata.set(META_CERT_PREFIX + "isCA", Boolean.toString(isCA));
        metadata.set(META_CERT_PREFIX + "selfSigned", Boolean.toString(selfSigned));
        metadata.set(META_CERT_PREFIX + "subjectKeyIdentifier", subjectKeyIdentifier);
        metadata.set(META_CERT_PREFIX + "authorityKeyIdentifier", authorityKeyIdentifier);
        metadata.set(CryptoObjectLinks.META_CERT_SUBJECT_NAME_HASH, subjectNameHash);
        metadata.set(CryptoObjectLinks.META_CERT_ISSUER_NAME_HASH, issuerNameHash);
        for (String keyUsage : keyUsages) {
            metadata.add(META_CERT_PREFIX + "keyUsage", keyUsage);
        }
        for (String eku : extendedKeyUsages) {
            metadata.add(META_CERT_PREFIX + "extendedKeyUsage", eku);
        }
        for (String email : emails) {
            metadata.add(META_CERT_PREFIX + "email", email);
        }

        // links to the keys and requests with the same public key, to the issuer certificate and to its CRLs
        CryptoObjectLinks.linkToPublicKey(metadata, publicKeyId);
        if (!selfSigned) {
            CryptoObjectLinks.linkToIssuerCertificate(metadata, issuerNameHash, authorityKeyIdentifier);
        }
        CryptoObjectLinks.linkToIssuerCRLs(metadata, issuerNameHash,
                authorityKeyIdentifier == null && selfSigned ? subjectKeyIdentifier : authorityKeyIdentifier);

        String keyDetails = keySize > 0 ? getString("CryptoObjectParser.Key.Bits", Integer.toString(keySize)) : "";
        if (StringUtils.isNotBlank(curve)) {
            keyDetails = keyDetails.isEmpty() ? curve : keyDetails + ", " + curve;
        }

        HtmlTableWriter table = new HtmlTableWriter(xhtml);

        table.startTable();
        table.addRow(true, getString("CryptoObjectParser.Cert.Subject"), subject);
        table.addRow(true, getString("CryptoObjectParser.Cert.Issuer"), issuer);
        table.addRow(true, getString("CryptoObjectParser.Cert.SerialNumber"), serialNumber + " (0x" + serialNumberHex + ")");
        table.addRow(true, getString("CryptoObjectParser.Cert.ValidFrom"), df.format(certHolder.getNotBefore()));
        table.addRow(true, getString("CryptoObjectParser.Cert.ValidTo"), df.format(certHolder.getNotAfter()));
        table.addRow(true, getString("CryptoObjectParser.Cert.PublicKeyAlgorithm"), pubKeyAlg + (keyDetails.isEmpty() ? "" : " (" + keyDetails + ")"));
        table.addRow(true, getString("CryptoObjectParser.Cert.SignatureAlgorithm"), signatureAlgorithm);
        table.addRow(true, getString("CryptoObjectParser.Cert.CertificateAuthority"), yesNo(isCA));
        table.addRow(true, getString("CryptoObjectParser.Cert.SelfSigned"), yesNo(selfSigned));
        writeListRow(table, xhtml, getString("CryptoObjectParser.Cert.KeyUsage"), keyUsages);
        writeListRow(table, xhtml, getString("CryptoObjectParser.Cert.ExtendedKeyUsage"), extendedKeyUsages);
        table.addRow(true, getString("CryptoObjectParser.Cert.FingerprintSHA1"), sha1);
        table.addRow(true, getString("CryptoObjectParser.Cert.FingerprintSHA256"), sha256);
        table.addOptionalRow(getString("CryptoObjectParser.PublicKeyId"), publicKeyId);
        table.addOptionalRow(getString("CryptoObjectParser.Cert.SubjectKeyIdentifier"), subjectKeyIdentifier);
        table.addOptionalRow(getString("CryptoObjectParser.Cert.AuthorityKeyIdentifier"), authorityKeyIdentifier);

        // Alternative Names
        table.startRow(getString("CryptoObjectParser.Cert.AlternativeNames"));
        if (alternativeNamesError != null) {
            xhtml.characters(alternativeNamesError);
        } else if (alternativeNames.isEmpty() && icpBrasilData.isEmpty()) {
            xhtml.element("em", getString("CryptoObjectParser.Cert.NoAlternativeNamesFound"));
        } else {
            xhtml.startElement("ul");
            for (String alternativeName : alternativeNames) {
                xhtml.element("li", alternativeName);
            }
            xhtml.endElement("ul");
        }
        table.endRow();

        table.endTable();

        // ICP-Brasil data
        if (!icpBrasilData.isEmpty()) {
            xhtml.element("h4", getString("CryptoObjectParser.Cert.ICPBrasil"));
            table.startTable();
            for (Map.Entry<String, String> entry : icpBrasilData.entrySet()) {
                table.addRow(true, entry.getKey(), entry.getValue());
            }
            table.endTable();
        }

        writeDump(dumpAsString(cert), xhtml, false);
    }

    /**
     * @return true if the certificate subject and issuer are the same and its signature is verified with its own public key
     */
    private static boolean isSelfSigned(X509Certificate cert, PublicKey publicKey) {
        if (publicKey == null) {
            return false;
        }
        try {
            if (!cert.getSubjectX500Principal().equals(cert.getIssuerX500Principal())) {
                return false;
            }
            cert.verify(publicKey, BouncyCastleProvider.PROVIDER_NAME);
            return true;
        } catch (GeneralSecurityException | RuntimeException e) {
            return false;
        }
    }

    /**
     * @return the name of the algorithm or its OID if the name is not known
     */
    private static String getAlgorithmName(ASN1ObjectIdentifier oid) {
        return CertificateUtils.getAlgorithmName(oid);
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

    /**
     * @return the first value of the given attribute of the name, or null if not present or malformed
     */
    private static String getFirstNameValue(X500Name name, ASN1ObjectIdentifier attributeType) {
        try {
            RDN[] rdns = name.getRDNs(attributeType);
            if (rdns.length == 0) {
                return null;
            }
            return IETFUtils.valueToString(rdns[0].getFirst().getValue());
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * Processes an entry of the subject alternative names extension, as returned by
     * {@link JcaX509ExtensionUtils#getSubjectAlternativeNames}: a list with the name type and its value.
     */
    private void processAlternativeName(List<?> alternativeName, List<String> alternativeNames, Map<String, String> icpBrasilData, Set<String> emails,
            Metadata metadata) {

        if (alternativeName.size() != 2) {
            return;
        }

        Object type = alternativeName.get(0);
        Object value = alternativeName.get(1);

        if (Integer.valueOf(GeneralName.rfc822Name).equals(type) && value != null) {
            emails.add(value.toString());
        }

        X509OtherName otherName = null;
        if (value instanceof byte[]) {
            try {
                otherName = X509OtherName.fromByteArray((byte[]) value);
            } catch (Exception e) {
                // not an OtherName
            }
        }

        String altName = processAlternativeNameValue(value, otherName);
        if (altName != null) {
            metadata.add(META_CERT_PREFIX + "alternativeNames", altName);
        }

        if (otherName != null && otherName.isICPBrasil()) {
            processICPBrasilName(otherName, icpBrasilData, metadata);
        } else {
            alternativeNames.add(altName != null ? altName : "---");
        }
    }

    private String processAlternativeNameValue(Object value, X509OtherName otherName) {

        if (value instanceof byte[]) {
            if (otherName == null) {
                return Hex.toHexString((byte[]) value);
            }
            try {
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

    /**
     * Adds the fields of an ICP-Brasil OtherName to the map shown in the preview and to their own metadata.
     */
    private void processICPBrasilName(X509OtherName otherName, Map<String, String> icpBrasilData, Metadata metadata) {

        String oid = otherName.getTypeID().getId();
        String label = getOrDefault("ICPBrasil.OtherName." + oid, oid);
        String notDefined = getString("CryptoObjectParser.NotDefined");

        if (otherName.hasPessoaFisicaData()) {
            // 2.16.76.1.3.1 has the data of the certificate holder and 2.16.76.1.3.4 the data of the responsible for the company
            String metaPrefix = X509OtherName.OID_RESPONSAVEL_DADOS.equals(oid) ? META_ICP_PREFIX + "responsible:" : META_ICP_PREFIX;
            try {
                for (Map.Entry<PessoaFisicaField, String> entry : otherName.getPessoaFisicaData().entrySet()) {
                    String value = StringUtils.trimToNull(entry.getValue());
                    // values with only zeros are not defined
                    if (value != null && StringUtils.containsOnly(value.replace("/", ""), '0')) {
                        value = null;
                    }
                    icpBrasilData.put(label + " - " + getString("ICPBrasil.OtherName.PessoaFisica." + entry.getKey()), value != null ? value : notDefined);
                    if (value != null) {
                        metadata.add(metaPrefix + ICP_FIELD_TO_META.get(entry.getKey()), value);
                    }
                }
                return;
            } catch (RuntimeException e) {
                // malformed data: shows the raw value below
            }
        }

        String value = StringUtils.trimToNull(otherName.getDecodedValue());
        icpBrasilData.put(label, value != null ? value : notDefined);

        String metaName = ICP_OID_TO_META.get(oid);
        if (value != null && metaName != null) {
            // the voter registration number is followed by the zone, section and city
            if ("voterRegistration".equals(metaName) && value.length() > 12) {
                value = value.substring(0, 12);
            }
            metadata.add(META_ICP_PREFIX + metaName, value);
        }
    }

    private void processCRL(X509CRL crl, XHTMLContentHandler xhtml, Metadata metadata, ParseContext context)
            throws SAXException, CRLException, IOException {

        startObject(TYPE_CRL, xhtml, metadata);

        X509CRLHolder crlHolder = new X509CRLHolder(crl.getEncoded());
        DateFormat df = createDateFormat();
        String notDefined = getString("CryptoObjectParser.NotDefined");

        String issuer = nameToString(crlHolder.getIssuer());
        String issuerNameHash = CertificateUtils.getNameHash(crlHolder.getIssuer());
        String signatureAlgorithm = safe(() -> crl.getSigAlgName());
        String crlNumber = safe(() -> {
            Extension extension = crlHolder.getExtension(Extension.cRLNumber);
            return extension != null ? CRLNumber.getInstance(extension.getParsedValue()).getCRLNumber().toString() : null;
        });
        String authorityKeyIdentifier = crlHolder.getExtensions() == null ? null : safe(() -> {
            AuthorityKeyIdentifier aki = AuthorityKeyIdentifier.fromExtensions(crlHolder.getExtensions());
            return aki != null ? CertificateUtils.toHex(aki.getKeyIdentifier()) : null;
        });

        // null if there is no revoked certificate
        Set<? extends X509CRLEntry> revokedCertificates = safe(() -> crl.getRevokedCertificates());
        int revokedCount = revokedCertificates != null ? revokedCertificates.size() : 0;

        metadata.set(META_CRL_PREFIX + "issuer", issuer);
        metadata.set(META_CRL_PREFIX + "thisUpdate", DateUtil.dateToString(crlHolder.getThisUpdate()));
        // nextUpdate is optional
        Date nextUpdate = crlHolder.getNextUpdate();
        if (nextUpdate != null) {
            metadata.set(META_CRL_PREFIX + "nextUpdate", DateUtil.dateToString(nextUpdate));
        }
        metadata.set(META_CRL_PREFIX + "crlNumber", crlNumber);
        metadata.set(META_CRL_PREFIX + "signatureAlgorithm", signatureAlgorithm);
        metadata.set(META_CRL_PREFIX + "authorityKeyIdentifier", authorityKeyIdentifier);
        metadata.set(CryptoObjectLinks.META_CRL_ISSUER_NAME_HASH, issuerNameHash);
        CryptoObjectLinks.linkToIssuerCertificate(metadata, issuerNameHash, authorityKeyIdentifier);
        metadata.set(META_CRL_PREFIX + "revokedCount", Integer.toString(revokedCount));

        HtmlTableWriter table = new HtmlTableWriter(xhtml);

        table.startTable();
        table.addRow(true, getString("CryptoObjectParser.CRL.Issuer"), issuer);
        table.addRow(true, getString("CryptoObjectParser.CRL.ThisUpdate"), df.format(crlHolder.getThisUpdate()));
        table.addRow(true, getString("CryptoObjectParser.CRL.NextUpdate"), nextUpdate != null ? df.format(nextUpdate) : notDefined);
        table.addOptionalRow(getString("CryptoObjectParser.CRL.Number"), crlNumber);
        table.addOptionalRow(getString("CryptoObjectParser.CRL.SignatureAlgorithm"), signatureAlgorithm);
        table.addOptionalRow(getString("CryptoObjectParser.Cert.AuthorityKeyIdentifier"), authorityKeyIdentifier);
        table.addRow(true, getString("CryptoObjectParser.CRL.RevokedCount"), Integer.toString(revokedCount));
        table.endTable();

        // revoked certificates
        if (revokedCount > 0) {
            xhtml.element("h4", getString("CryptoObjectParser.CRL.RevokedCount"));
            table.startTable();
            table.addHeaderRow(getString("CryptoObjectParser.CRL.RevokedSerialNumber"), //
                    getString("CryptoObjectParser.CRL.RevocationDate"), //
                    getString("CryptoObjectParser.CRL.RevocationReason"));
            int rows = 0;
            for (X509CRLEntry entry : revokedCertificates) {
                if (rows++ >= MAX_REVOKED_ROWS) {
                    break;
                }
                String serialNumber = safe(() -> toHex(entry.getSerialNumber()));
                Date revocationDate = safe(() -> entry.getRevocationDate());
                String reason = safe(() -> entry.getRevocationReason() != null ? entry.getRevocationReason().toString() : null);
                table.addRow(false, serialNumber, revocationDate != null ? df.format(revocationDate) : null, reason);
            }
            table.endTable();
            if (revokedCount > MAX_REVOKED_ROWS) {
                xhtml.element("p", getString("CryptoObjectParser.CRL.MoreEntries", Integer.toString(revokedCount - MAX_REVOKED_ROWS)));
            }
        }

        writeDump(dumpAsString(crl), xhtml, false);
    }

    private void processTrustedCertificateBlock(X509TrustedCertificateBlock block, XHTMLContentHandler xhtml, Metadata metadata, ParseContext context)
            throws SAXException, IOException {

        startObject(TYPE_TRUSTED_CERTIFICATE, xhtml, metadata);

        EmbeddedDocumentExtractor extractor = createdEmbeddedDocumentExtractor(context);
        List<String> certNames = new ArrayList<>();
        addEmbeddedCertificate(block.getCertificateHolder(), "certificate", 0, certNames, extractor);

        HtmlTableWriter table = new HtmlTableWriter(xhtml);
        table.startTable();
        writeListRow(table, xhtml, getString("CryptoObjectParser.ExtractedItems"), certNames);
        table.endTable();
    }

    /**
     * PKCS#12 containers normally have their contents encrypted with a password. The contents that are not encrypted, or
     * that are encrypted with an empty password, are extracted as subitems: certificates, private keys and encrypted
     * private keys (which have their own encryption).
     */
    private void processPfx(Pfx pfx, XHTMLContentHandler xhtml, Metadata metadata, ParseContext context) throws SAXException, IOException {

        startObject(TYPE_PKCS12, xhtml, metadata);

        PKCS12PfxPdu pdu = new PKCS12PfxPdu(pfx);
        EmbeddedDocumentExtractor extractor = createdEmbeddedDocumentExtractor(context);

        String macAlgorithm = pdu.hasMac() ? safe(() -> getAlgorithmName(pdu.getMacAlgorithmID().getAlgorithm())) : null;
        metadata.set(META_PKCS12_PREFIX + "macAlgorithm", macAlgorithm);

        List<String> contents = new ArrayList<>();
        List<String> extractedItems = new ArrayList<>();
        Set<String> encryptionAlgorithms = new LinkedHashSet<>();
        boolean passwordRequired = false;
        int[] index = { 0 };

        org.bouncycastle.asn1.pkcs.ContentInfo[] contentInfos = safe(() -> pdu.getContentInfos());
        if (contentInfos != null) {
            for (org.bouncycastle.asn1.pkcs.ContentInfo contentInfo : contentInfos) {
                try {
                    PKCS12SafeBag[] safeBags;
                    if (PKCSObjectIdentifiers.encryptedData.equals(contentInfo.getContentType())) {
                        String algorithm = getAlgorithmName(
                                EncryptedData.getInstance(contentInfo.getContent()).getEncryptionAlgorithm().getAlgorithm());
                        encryptionAlgorithms.add(algorithm);
                        // many containers are exported with an empty password or the default keystore password
                        safeBags = openEncryptedSafeBags(contentInfo);
                        if (safeBags == null) {
                            passwordRequired = true;
                            contents.add(getString("CryptoObjectParser.PKCS12.EncryptedContent", algorithm));
                            continue;
                        }
                        boolean emptyPassword = lastContainerPassword.length == 0;
                        contents.add(getString(emptyPassword ? "CryptoObjectParser.PKCS12.EmptyPassword" : "CryptoObjectParser.PKCS12.DefaultPassword",
                                algorithm));
                    } else {
                        safeBags = new PKCS12SafeBagFactory(contentInfo).getSafeBags();
                        contents.add(getString("CryptoObjectParser.PKCS12.PlainContent"));
                    }
                    for (PKCS12SafeBag safeBag : safeBags) {
                        processSafeBag(safeBag, index, extractedItems, encryptionAlgorithms, extractor);
                    }
                } catch (Exception e) {
                    logger.warn("Error processing PKCS#12 content: " + e);
                }
            }
        }

        metadata.set(META_PKCS12_PREFIX + "passwordRequired", Boolean.toString(passwordRequired));
        metadata.set(META_PKCS12_PREFIX + "expanded", Boolean.toString(!passwordRequired));
        for (String algorithm : encryptionAlgorithms) {
            metadata.add(META_PKCS12_PREFIX + "encryptionAlgorithm", algorithm);
        }

        HtmlTableWriter table = new HtmlTableWriter(xhtml);
        table.startTable();
        table.addRow(true, getString("CryptoObjectParser.PKCS12.MacAlgorithm"),
                macAlgorithm != null ? macAlgorithm : getString("CryptoObjectParser.NotDefined"));
        writeListRow(table, xhtml, getString("CryptoObjectParser.CMS.Content"), contents);
        writeListRow(table, xhtml, getString("CryptoObjectParser.ExtractedItems"), extractedItems);
        table.endTable();

        writeDump(dumpAsString(pfx), xhtml, true);
    }

    /**
     * Java (JKS and JCEKS) and Bouncy Castle (BKS) keystores. The certificates and the keys are extracted as subitems.
     * The keys are usually encrypted with the password of their entry, which is not tried here.
     */
    private void processKeystore(KeystoreDecoder.Keystore keystore, XHTMLContentHandler xhtml, Metadata metadata, ParseContext context)
            throws SAXException, IOException {

        startObject(TYPE_KEYSTORE, xhtml, metadata);

        EmbeddedDocumentExtractor extractor = createdEmbeddedDocumentExtractor(context);
        DateFormat df = createDateFormat();

        metadata.set(META_KEYSTORE_PREFIX + "format", keystore.format);
        metadata.set(META_KEYSTORE_PREFIX + "entryCount", Integer.toString(keystore.entries.size()));
        metadata.set(META_KEYSTORE_PREFIX + "expanded", Boolean.toString(expandKeystores));

        HtmlTableWriter table = new HtmlTableWriter(xhtml);
        table.startTable();
        table.addRow(true, getString("CryptoObjectParser.Keystore.Format"),
                getString("CryptoObjectParser.Keystore.FormatVersion", keystore.format, Integer.toString(keystore.version)));
        table.addRow(true, getString("CryptoObjectParser.Keystore.Entries"), Integer.toString(keystore.entries.size()));
        table.endTable();

        if (keystore.incomplete) {
            xhtml.element("p", getString("CryptoObjectParser.Keystore.Incomplete"));
        }
        if (!expandKeystores) {
            // the extraction of the entries is disabled, see setExpandKeystores
            xhtml.element("p", getString("CryptoObjectParser.Keystore.NotExpanded"));
        }
        if (keystore.entries.isEmpty()) {
            return;
        }

        table.startTable();
        List<String> header = new ArrayList<>(Arrays.asList(getString("CryptoObjectParser.Keystore.Alias"), //
                getString("CryptoObjectParser.Keystore.EntryType"), //
                getString("CryptoObjectParser.Keystore.CreationDate")));
        if (expandKeystores) {
            header.add(getString("CryptoObjectParser.ExtractedItems"));
        }
        table.addHeaderRow(header.toArray(new String[0]));

        int certIndex = 0;
        int keyIndex = 0;
        for (KeystoreDecoder.Entry entry : keystore.entries) {
            metadata.add(META_KEYSTORE_PREFIX + "alias", entry.alias);

            List<String> extractedItems = new ArrayList<>();
            // the view still lists the entries even when the extraction is disabled
            try {
                if (expandKeystores && entry.encryptedPrivateKey != null) {
                    addEmbbeddedObject(entry.encryptedPrivateKey, String.format("encryptedPrivateKey-%d.der", keyIndex++), extractor);
                    extractedItems.add(getString("CryptoObjectParser.Type." + TYPE_ENCRYPTED_PRIVATE_KEY));
                }
                if (expandKeystores && entry.key != null) {
                    // keys stored without encryption: private keys are encoded as PKCS#8 and public keys as X.509
                    if ("PKCS#8".equals(entry.keyFormat) || "PKCS8".equals(entry.keyFormat)) {
                        addEmbbeddedObject(entry.key, String.format("privateKey-%d.der", keyIndex++), extractor);
                        extractedItems.add(getString("CryptoObjectParser.Type." + TYPE_PRIVATE_KEY));
                    } else if ("X.509".equals(entry.keyFormat) || "X509".equals(entry.keyFormat)) {
                        addEmbbeddedObject(entry.key, String.format("publicKey-%d.der", keyIndex++), extractor);
                        extractedItems.add(getString("CryptoObjectParser.Type." + TYPE_PUBLIC_KEY));
                    }
                }
                for (byte[] certificate : expandKeystores ? entry.certificates : java.util.Collections.<byte[]>emptyList()) {
                    X509CertificateHolder holder = safe(() -> {
                        try {
                            return new X509CertificateHolder(certificate);
                        } catch (IOException e) {
                            return null;
                        }
                    });
                    if (holder != null) {
                        certIndex = addEmbeddedCertificate(holder, "certificate", certIndex, extractedItems, extractor);
                    }
                }
            } catch (RuntimeException e) {
                logger.warn("Error extracting keystore entry: " + e);
            }

            List<String> row = new ArrayList<>(Arrays.asList(entry.alias, //
                    getString("CryptoObjectParser.Keystore.Entry." + entry.type.getName()), //
                    entry.date != null ? df.format(entry.date) : null));
            if (expandKeystores) {
                row.add(String.join("; ", extractedItems));
            }
            table.addRow(false, row.toArray(new String[0]));
        }
        table.endTable();
    }

    /** Password that opened the last encrypted content, set by {@link #openEncryptedSafeBags}. */
    private char[] lastContainerPassword = {};

    /**
     * Tries to open an encrypted PKCS#12 content with the known passwords.
     *
     * @return the safe bags, or null if none of the passwords worked
     */
    private PKCS12SafeBag[] openEncryptedSafeBags(org.bouncycastle.asn1.pkcs.ContentInfo contentInfo) {
        for (char[] password : CONTAINER_PASSWORDS) {
            try {
                PKCS12SafeBag[] safeBags = new PKCS12SafeBagFactory(contentInfo, new JcePKCSPBEInputDecryptorProviderBuilder()
                        .setProvider(BouncyCastleProvider.PROVIDER_NAME).build(password)).getSafeBags();
                lastContainerPassword = password;
                return safeBags;
            } catch (Exception e) {
                // tries the next password
            }
        }
        return null;
    }

    private void processSafeBag(PKCS12SafeBag safeBag, int[] index, List<String> extractedItems, Set<String> encryptionAlgorithms,
            EmbeddedDocumentExtractor extractor) throws SAXException, IOException {

        Object value = safeBag.getBagValue();

        if (value instanceof X509CertificateHolder) {
            index[0] = addEmbeddedCertificate((X509CertificateHolder) value, "certificate", index[0], extractedItems, extractor);

        } else if (value instanceof PKCS8EncryptedPrivateKeyInfo) {
            EncryptedPrivateKeyInfo encryptedKey = ((PKCS8EncryptedPrivateKeyInfo) value).toASN1Structure();
            encryptionAlgorithms.add(getAlgorithmName(encryptedKey.getEncryptionAlgorithm().getAlgorithm()));
            addEmbbeddedObject(encryptedKey.getEncoded(), String.format("encryptedPrivateKey-%d.der", index[0]++), extractor);
            extractedItems.add(getString("CryptoObjectParser.Type." + TYPE_ENCRYPTED_PRIVATE_KEY));

        } else if (value instanceof PrivateKeyInfo) {
            addEmbbeddedObject(((PrivateKeyInfo) value).getEncoded(), String.format("privateKey-%d.der", index[0]++), extractor);
            extractedItems.add(getString("CryptoObjectParser.Type." + TYPE_PRIVATE_KEY));
        }
    }

    private void processCSR(PKCS10CertificationRequest csr, XHTMLContentHandler xhtml, Metadata metadata, ParseContext context) throws SAXException {

        startObject(TYPE_CSR, xhtml, metadata);

        SubjectPublicKeyInfo spki = csr.getSubjectPublicKeyInfo();

        String subject = nameToString(csr.getSubject());
        String signatureAlgorithm = getAlgorithmName(csr.getSignatureAlgorithm().getAlgorithm());
        String publicKeyAlgorithm = getAlgorithmName(spki.getAlgorithm().getAlgorithm());
        String curve = CertificateUtils.getECCurveName(spki.getAlgorithm());
        String publicKeyId = CertificateUtils.getPublicKeyId(spki);
        int keySize = CertificateUtils.getKeySize(toPublicKey(spki));

        metadata.set(META_PUBLIC_KEY_ID, publicKeyId);
        CryptoObjectLinks.linkToPublicKey(metadata, publicKeyId);
        metadata.set(META_CSR_PREFIX + "subject", subject);
        metadata.set(META_CSR_PREFIX + "signatureAlgorithm", signatureAlgorithm);
        metadata.set(META_CSR_PREFIX + "publicKey:algorithm", publicKeyAlgorithm);
        if (keySize > 0) {
            metadata.set(META_CSR_PREFIX + "publicKey:keySize", Integer.toString(keySize));
        }
        metadata.set(META_CSR_PREFIX + "publicKey:ecCurve", curve);

        String keyDetails = keySize > 0 ? getString("CryptoObjectParser.Key.Bits", Integer.toString(keySize)) : "";
        if (StringUtils.isNotBlank(curve)) {
            keyDetails = keyDetails.isEmpty() ? curve : keyDetails + ", " + curve;
        }

        HtmlTableWriter table = new HtmlTableWriter(xhtml);

        table.startTable();
        table.addRow(true, getString("CryptoObjectParser.CSR.Subject"), subject);
        table.addRow(true, getString("CryptoObjectParser.CSR.SignatureAlgorithm"), signatureAlgorithm);
        table.addRow(true, getString("CryptoObjectParser.CSR.PublicKeyAlgorithm"), publicKeyAlgorithm + (keyDetails.isEmpty() ? "" : " (" + keyDetails + ")"));
        table.addOptionalRow(getString("CryptoObjectParser.PublicKeyId"), publicKeyId);
        table.endTable();

        writeDump(dumpAsString(csr.toASN1Structure()), xhtml, false);
    }

    /**
     * @return the JCA key or null if it is malformed or not supported
     */
    private static PublicKey toPublicKey(SubjectPublicKeyInfo spki) {
        try {
            return new JcaPEMKeyConverter().setProvider(BouncyCastleProvider.PROVIDER_NAME).getPublicKey(spki);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * @return the JCA key or null if it is malformed or not supported
     */
    private static PrivateKey toPrivateKey(PrivateKeyInfo privateKeyInfo) {
        try {
            return new JcaPEMKeyConverter().setProvider(BouncyCastleProvider.PROVIDER_NAME).getPrivateKey(privateKeyInfo);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Sets the metadata and writes the table with the properties of a key.
     *
     * @param key         the JCA key, or null if it could not be decoded
     * @param algorithmId the algorithm of the key
     */
    private void writeKeyInfo(Key key, org.bouncycastle.asn1.x509.AlgorithmIdentifier algorithmId, String publicKeyId, XHTMLContentHandler xhtml,
            Metadata metadata) throws SAXException {

        String algorithm = key != null ? key.getAlgorithm() : getAlgorithmName(algorithmId.getAlgorithm());
        String format = key != null ? key.getFormat() : null;
        int keySize = key != null ? CertificateUtils.getKeySize(key) : -1;
        String curve = algorithmId != null ? CertificateUtils.getECCurveName(algorithmId) : null;

        metadata.set(META_PUBLIC_KEY_ID, publicKeyId);
        CryptoObjectLinks.linkToPublicKey(metadata, publicKeyId);
        metadata.set(META_KEY_PREFIX + "algorithm", algorithm);
        metadata.set(META_KEY_PREFIX + "format", format);
        if (keySize > 0) {
            metadata.set(META_KEY_PREFIX + "keySize", Integer.toString(keySize));
        }
        metadata.set(META_KEY_PREFIX + "ecCurve", curve);
        metadata.set(META_KEY_PREFIX + "encrypted", Boolean.FALSE.toString());

        HtmlTableWriter table = new HtmlTableWriter(xhtml);

        table.startTable();
        table.addRow(true, getString("CryptoObjectParser.Key.Algorithm"), algorithm);
        if (keySize > 0) {
            table.addRow(true, getString("CryptoObjectParser.Key.Size"), getString("CryptoObjectParser.Key.Bits", Integer.toString(keySize)));
        }
        table.addOptionalRow(getString("CryptoObjectParser.Key.Curve"), curve);
        table.addOptionalRow(getString("CryptoObjectParser.Key.Format"), format);
        table.addOptionalRow(getString("CryptoObjectParser.PublicKeyId"), publicKeyId);
        table.endTable();
    }

    private void processPrivateKey(PrivateKey key, XHTMLContentHandler xhtml, Metadata metadata, ParseContext context) throws SAXException {

        startObject(TYPE_PRIVATE_KEY, xhtml, metadata);

        org.bouncycastle.asn1.x509.AlgorithmIdentifier algorithmId = safe(() -> PrivateKeyInfo.getInstance(key.getEncoded()).getPrivateKeyAlgorithm());

        writeKeyInfo(key, algorithmId, CertificateUtils.getPublicKeyId(key), xhtml, metadata);

        writeDump(dumpAsString(key), xhtml, false);
    }

    private void processPublicKey(PublicKey key, XHTMLContentHandler xhtml, Metadata metadata, ParseContext context) throws SAXException {

        startObject(TYPE_PUBLIC_KEY, xhtml, metadata);

        SubjectPublicKeyInfo spki = safe(() -> SubjectPublicKeyInfo.getInstance(key.getEncoded()));

        writeKeyInfo(key, spki != null ? spki.getAlgorithm() : null, spki != null ? CertificateUtils.getPublicKeyId(spki) : null, xhtml, metadata);

        writeDump(dumpAsString(key), xhtml, false);
    }

    private void processPEMKeyPair(PEMKeyPair kp, XHTMLContentHandler xhtml, Metadata metadata, ParseContext context)
            throws SAXException, IOException {

        startObject(TYPE_KEY_PAIR, xhtml, metadata);

        EmbeddedDocumentExtractor extractor = createdEmbeddedDocumentExtractor(context);

        List<String> extractedItems = new ArrayList<>();
        if (kp.getPublicKeyInfo() != null) {
            addEmbbeddedObject(kp.getPublicKeyInfo().getEncoded(), "publicKey.der", extractor);
            extractedItems.add(getString("CryptoObjectParser.Type." + TYPE_PUBLIC_KEY));
        }

        if (kp.getPrivateKeyInfo() != null) {
            addEmbbeddedObject(kp.getPrivateKeyInfo().getEncoded(), "privateKey.der", extractor);
            extractedItems.add(getString("CryptoObjectParser.Type." + TYPE_PRIVATE_KEY));
        }

        SubjectPublicKeyInfo spki = kp.getPublicKeyInfo();
        if (spki != null) {
            writeKeyInfo(toPublicKey(spki), spki.getAlgorithm(), CertificateUtils.getPublicKeyId(spki), xhtml, metadata);
            // the format refers to the encoding of a single key
            metadata.remove(META_KEY_PREFIX + "format");
        }

        HtmlTableWriter table = new HtmlTableWriter(xhtml);
        table.startTable();
        writeListRow(table, xhtml, getString("CryptoObjectParser.ExtractedItems"), extractedItems);
        table.endTable();
    }

    private void processSubjectPublicKeyInfo(SubjectPublicKeyInfo publicKey, XHTMLContentHandler xhtml, Metadata metadata, ParseContext context)
            throws SAXException {

        startObject(TYPE_PUBLIC_KEY, xhtml, metadata);

        writeKeyInfo(toPublicKey(publicKey), publicKey.getAlgorithm(), CertificateUtils.getPublicKeyId(publicKey), xhtml, metadata);

        writeDump(dumpAsString(publicKey), xhtml, false);
    }

    private void processPrivateKeyInfo(PrivateKeyInfo privateKey, XHTMLContentHandler xhtml, Metadata metadata, ParseContext context)
            throws SAXException {

        startObject(TYPE_PRIVATE_KEY, xhtml, metadata);

        PrivateKey key = toPrivateKey(privateKey);

        writeKeyInfo(key, privateKey.getPrivateKeyAlgorithm(), key != null ? CertificateUtils.getPublicKeyId(key) : null, xhtml, metadata);

        writeDump(dumpAsString(privateKey), xhtml, false);
    }

    private void processEncryptedPrivateKeyInfo(EncryptedPrivateKeyInfo epki, XHTMLContentHandler xhtml, Metadata metadata, ParseContext context)
            throws SAXException {

        startObject(TYPE_ENCRYPTED_PRIVATE_KEY, xhtml, metadata);

        writeEncryptedKeyInfo(getAlgorithmName(epki.getEncryptionAlgorithm().getAlgorithm()), xhtml, metadata);

        writeDump(dumpAsString(epki), xhtml, false);
    }

    private void processEncryptedKeyPair(PEMEncryptedKeyPair obj, XHTMLContentHandler xhtml, Metadata metadata, ParseContext context)
            throws SAXException {

        startObject(TYPE_ENCRYPTED_KEY_PAIR, xhtml, metadata);

        writeEncryptedKeyInfo(obj.getDekAlgName(), xhtml, metadata);
    }

    private void writeEncryptedKeyInfo(String encryptionAlgorithm, XHTMLContentHandler xhtml, Metadata metadata) throws SAXException {

        metadata.set(META_KEY_PREFIX + "encrypted", Boolean.TRUE.toString());
        metadata.set(META_KEY_PREFIX + "encryptionAlgorithm", encryptionAlgorithm);

        xhtml.element("p", getString("CryptoObjectParser.EncryptedPrivateKey"));

        HtmlTableWriter table = new HtmlTableWriter(xhtml);

        table.startTable();
        table.addRow(true, getString("CryptoObjectParser.Key.EncryptionAlgorithm"), encryptionAlgorithm);
        table.endTable();
    }

    private void processECParameters(X9ECParameters obj, XHTMLContentHandler xhtml, Metadata metadata, ParseContext context) throws SAXException {

        startObject(TYPE_EC_PARAMETERS, xhtml, metadata);

        writeDump(dumpAsString(obj), xhtml, false);
    }

    private void processAttributeCertificateHolder(X509AttributeCertificateHolder obj, Metadata metadata, XHTMLContentHandler xhtml,
            ParseContext context) throws SAXException {

        startObject(TYPE_ATTRIBUTE_CERTIFICATE, xhtml, metadata);

        writeDump(dumpAsString(obj.toASN1Structure()), xhtml, false);
    }

    private void processASN1ObjectIdentifier(ASN1ObjectIdentifier obj, XHTMLContentHandler xhtml, Metadata metadata, ParseContext context)
            throws SAXException {

        startObject(TYPE_OID, xhtml, metadata);

        metadata.set(META_PREFIX + "oid", obj.getId());

        xhtml.element("p", obj.getId());
    }

    /**
     * Writes the raw dump of the object. It is written in a collapsed section if it is very large or if requested (e.g.
     * objects with embedded content).
     */
    private void writeDump(String dump, XHTMLContentHandler xhtml, boolean collapse) throws SAXException {

        if (dump.length() > MAX_DUMP_LENGTH) {
            dump = dump.substring(0, MAX_DUMP_LENGTH) + "\n" + getString("CryptoObjectParser.Truncated");
        }

        if (collapse || dump.length() > COLLAPSE_DUMP_LENGTH) {
            xhtml.startElement("details");
            xhtml.element("summary", getString("CryptoObjectParser.RawData"));
            xhtml.element("pre", dump);
            xhtml.endElement("details");
        } else {
            xhtml.element("pre", dump);
        }
    }

    private String dumpAsString(ASN1Encodable obj) {
        try {
            return ASN1Dump.dumpAsString(obj, true);
        } catch (Exception e) {
            logger.warn("Error encoding ASN1 object to String: " + e);
            return getString("CryptoObjectParser.ErrorEncodingString");
        }
    }

    private String dumpAsString(Object obj) {
        try {
            return obj.toString();
        } catch (Exception e) {
            logger.warn("Error encoding object to String: " + e);
            return getString("CryptoObjectParser.ErrorEncodingString");
        }
    }

}
