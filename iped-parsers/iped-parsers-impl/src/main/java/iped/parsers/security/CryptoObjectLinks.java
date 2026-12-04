package iped.parsers.security;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

import org.apache.commons.lang3.StringUtils;
import org.apache.tika.metadata.Metadata;
import org.bouncycastle.cms.SignerId;

import iped.parsers.util.CertificateUtils;
import iped.properties.ExtraProperties;

/**
 * Builds the queries used to link related crypto objects: a certificate to its issuer, to the CRLs of its issuer and to
 * the keys and requests with the same public key, a CRL to its issuer, a CMS to the certificates of its signers and
 * recipients, etc.
 * <p>
 * The queries are stored in {@link ExtraProperties#LINKED_ITEMS}. As the same query text can be rebuilt from the
 * metadata of the referenced object, it is also possible to find the items that reference an object, see
 * {@link #getReferencedByQueries(Function)}.
 */
public class CryptoObjectLinks {

    public static final String META_PUBLIC_KEY_ID = CryptoObjectParser.META_PUBLIC_KEY_ID;

    public static final String META_CERT_SUBJECT_KEY_ID = CryptoObjectParser.META_PREFIX + "certificate:subjectKeyIdentifier";
    public static final String META_CERT_AUTHORITY_KEY_ID = CryptoObjectParser.META_PREFIX + "certificate:authorityKeyIdentifier";
    public static final String META_CERT_SUBJECT_NAME_HASH = CryptoObjectParser.META_PREFIX + "certificate:subjectNameHash";
    public static final String META_CERT_ISSUER_NAME_HASH = CryptoObjectParser.META_PREFIX + "certificate:issuerNameHash";
    public static final String META_CERT_SERIAL_NUMBER_HEX = CryptoObjectParser.META_PREFIX + "certificate:serialNumberHex";

    public static final String META_CRL_AUTHORITY_KEY_ID = CryptoObjectParser.META_PREFIX + "crl:authorityKeyIdentifier";
    public static final String META_CRL_ISSUER_NAME_HASH = CryptoObjectParser.META_PREFIX + "crl:issuerNameHash";

    private CryptoObjectLinks() {
    }

    private static String term(String field, String value) {
        // the colons of the field name and the special characters of the value, like the sign of a negative serial
        // number, must be escaped in the query
        return field.replace(":", "\\:") + ":" + value.replaceAll("([^A-Za-z0-9])", "\\\\$1");
    }

    /**
     * Types of the objects that are linked by their public key.
     */
    private static final List<String> PUBLIC_KEY_OBJECT_TYPES = List.of(CryptoObjectParser.TYPE_CERTIFICATE, CryptoObjectParser.TYPE_CSR,
            CryptoObjectParser.TYPE_PRIVATE_KEY, CryptoObjectParser.TYPE_PUBLIC_KEY, CryptoObjectParser.TYPE_KEY_PAIR);

    /**
     * @param referencingType type of the object that makes the reference
     * @return query for the objects of the other types with the given public key. Objects of the same type are not
     *         returned because they would be mostly copies of the object itself, in the same or in another encoding
     */
    public static String byPublicKey(String publicKeyId, String referencingType) {
        return "(" + term(META_PUBLIC_KEY_ID, publicKeyId) + " && !" + term(CryptoObjectParser.META_OBJECT_TYPE, referencingType) + ")";
    }

    public static String certificateBySubjectKeyId(String keyIdentifier) {
        return term(META_CERT_SUBJECT_KEY_ID, keyIdentifier);
    }

    public static String certificateBySubjectName(String nameHash) {
        return term(META_CERT_SUBJECT_NAME_HASH, nameHash);
    }

    public static String certificateByIssuerAndSerial(String issuerNameHash, String serialNumberHex) {
        return "(" + term(META_CERT_ISSUER_NAME_HASH, issuerNameHash) + " && " + term(META_CERT_SERIAL_NUMBER_HEX, serialNumberHex) + ")";
    }

    public static String crlByAuthorityKeyId(String keyIdentifier) {
        return term(META_CRL_AUTHORITY_KEY_ID, keyIdentifier);
    }

    public static String crlByIssuerName(String nameHash) {
        return term(META_CRL_ISSUER_NAME_HASH, nameHash);
    }

    private static void addLink(Metadata metadata, String query) {
        for (String value : metadata.getValues(ExtraProperties.LINKED_ITEMS)) {
            if (value.equals(query)) {
                return;
            }
        }
        metadata.add(ExtraProperties.LINKED_ITEMS, query);
    }

    /**
     * Links an object to the objects of other types with the same public key, as a certificate to its private key.
     */
    public static void linkToPublicKey(Metadata metadata, String publicKeyId) {
        String type = metadata.get(CryptoObjectParser.META_OBJECT_TYPE);
        if (StringUtils.isNotBlank(publicKeyId) && type != null) {
            addLink(metadata, byPublicKey(publicKeyId, type));
        }
    }

    /**
     * Links an object to the certificate of its issuer. The issuer is searched by its name and, if informed, by its key
     * identifier.
     */
    public static void linkToIssuerCertificate(Metadata metadata, String issuerNameHash, String authorityKeyIdentifier) {
        if (StringUtils.isNotBlank(authorityKeyIdentifier)) {
            addLink(metadata, certificateBySubjectKeyId(authorityKeyIdentifier));
        }
        if (StringUtils.isNotBlank(issuerNameHash)) {
            addLink(metadata, certificateBySubjectName(issuerNameHash));
        }
    }

    /**
     * Links a certificate to the CRLs issued by its issuer.
     */
    public static void linkToIssuerCRLs(Metadata metadata, String issuerNameHash, String authorityKeyIdentifier) {
        if (StringUtils.isNotBlank(authorityKeyIdentifier)) {
            addLink(metadata, crlByAuthorityKeyId(authorityKeyIdentifier));
        }
        if (StringUtils.isNotBlank(issuerNameHash)) {
            addLink(metadata, crlByIssuerName(issuerNameHash));
        }
    }

    /**
     * Links an object to a certificate identified by its issuer and serial number or by its subject key identifier, as
     * the signers and recipients of a CMS.
     */
    public static void linkToCertificate(Metadata metadata, String issuerNameHash, String serialNumberHex, String subjectKeyIdentifier) {
        if (StringUtils.isNotBlank(issuerNameHash) && StringUtils.isNotBlank(serialNumberHex)) {
            addLink(metadata, certificateByIssuerAndSerial(issuerNameHash, serialNumberHex));
        }
        if (StringUtils.isNotBlank(subjectKeyIdentifier)) {
            addLink(metadata, certificateBySubjectKeyId(subjectKeyIdentifier));
        }
    }

    /**
     * Links an object to the certificate of a signer, as it is identified in the signature.
     */
    public static void linkToCertificate(Metadata metadata, SignerId signerId) {
        if (signerId == null) {
            return;
        }
        BigInteger serialNumber = signerId.getSerialNumber();
        linkToCertificate(metadata, CertificateUtils.getNameHash(signerId.getIssuer()),
                serialNumber != null ? serialNumber.toString(16).toUpperCase() : null, CertificateUtils.toHex(signerId.getSubjectKeyIdentifier()));
    }

    /**
     * Rebuilds, from the metadata of an item, the queries that other items would have used to link to it.
     *
     * @param metadataValues function that returns the values of a metadata of the item
     * @return the queries, exactly as they are stored in {@link ExtraProperties#LINKED_ITEMS} of the referencing items
     */
    public static List<String> getReferencedByQueries(Function<String, String[]> metadataValues) {
        Set<String> queries = new LinkedHashSet<>();

        List<String> types = values(metadataValues, CryptoObjectParser.META_OBJECT_TYPE);
        for (String publicKeyId : values(metadataValues, META_PUBLIC_KEY_ID)) {
            for (String referencingType : PUBLIC_KEY_OBJECT_TYPES) {
                if (!types.contains(referencingType)) {
                    queries.add(byPublicKey(publicKeyId, referencingType));
                }
            }
        }
        for (String keyIdentifier : values(metadataValues, META_CERT_SUBJECT_KEY_ID)) {
            queries.add(certificateBySubjectKeyId(keyIdentifier));
        }
        for (String nameHash : values(metadataValues, META_CERT_SUBJECT_NAME_HASH)) {
            queries.add(certificateBySubjectName(nameHash));
        }
        for (String issuerNameHash : values(metadataValues, META_CERT_ISSUER_NAME_HASH)) {
            for (String serialNumberHex : values(metadataValues, META_CERT_SERIAL_NUMBER_HEX)) {
                queries.add(certificateByIssuerAndSerial(issuerNameHash, serialNumberHex));
            }
        }
        for (String keyIdentifier : values(metadataValues, META_CRL_AUTHORITY_KEY_ID)) {
            queries.add(crlByAuthorityKeyId(keyIdentifier));
        }
        for (String nameHash : values(metadataValues, META_CRL_ISSUER_NAME_HASH)) {
            queries.add(crlByIssuerName(nameHash));
        }

        return new ArrayList<>(queries);
    }

    private static List<String> values(Function<String, String[]> metadataValues, String name) {
        List<String> result = new ArrayList<>();
        String[] values = metadataValues.apply(name);
        if (values != null) {
            for (String value : values) {
                if (StringUtils.isNotBlank(value)) {
                    result.add(value);
                }
            }
        }
        return result;
    }

}
