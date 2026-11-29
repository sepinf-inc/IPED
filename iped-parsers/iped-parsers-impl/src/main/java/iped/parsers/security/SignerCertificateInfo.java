package iped.parsers.security;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.bouncycastle.asn1.ASN1Encodable;
import org.bouncycastle.asn1.ASN1ObjectIdentifier;
import org.bouncycastle.asn1.ASN1Sequence;
import org.bouncycastle.asn1.ASN1String;
import org.bouncycastle.asn1.x500.RDN;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x500.style.BCStyle;
import org.bouncycastle.asn1.x500.style.IETFUtils;
import org.bouncycastle.asn1.x509.CertificatePolicies;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.Extensions;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.asn1.x509.OtherName;
import org.bouncycastle.asn1.x509.PolicyInformation;
import org.bouncycastle.asn1.x509.qualified.QCStatement;
import org.bouncycastle.cert.X509CertificateHolder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.parsers.security.icpbrasil.PessoaFisicaDataParser;
import iped.parsers.security.icpbrasil.PessoaFisicaDataParser.PessoaFisicaField;
import iped.parsers.security.icpbrasil.X509OtherName;

/**
 * Identity of a signer and technical indicators read from its certificate.
 *
 * The CPF and CNPJ come from the ICP-Brasil otherName fields of the subject
 * alternative name (DOC-ICP-04), decoded by {@link X509OtherName} and
 * {@link PessoaFisicaDataParser}, the same code used for certificate items. When they are absent, the "NAME:digits" common name
 * convention of ICP-Brasil certificates is used.
 *
 * The certificate policies and QC statements only say what the certificate
 * declares. They are not a qualified or advanced signature classification,
 * which requires validating the certificate chain.
 */
public class SignerCertificateInfo {

    private static final Logger LOGGER = LoggerFactory.getLogger(SignerCertificateInfo.class);

    private static final int CPF_LEN = 11;
    private static final int CNPJ_LEN = 14;

    private static final Pattern CN_WITH_ID = Pattern.compile("^(.*\\S)\\s*:\\s*(\\d{11}|\\d{14})$");

    private final String subjectDN;
    private final String issuerDN;
    private String name;
    private String responsibleName;
    private String organization;
    private final Set<String> emails = new LinkedHashSet<>();
    private final Set<String> cpfs = new LinkedHashSet<>();
    private final Set<String> cnpjs = new LinkedHashSet<>();
    private final List<String> certificatePolicies = new ArrayList<>();
    private final List<String> qcStatements = new ArrayList<>();

    public SignerCertificateInfo(X509CertificateHolder cert) {
        // BouncyCastle style, as for the timestamp authority: it names attributes like
        // emailAddress (E=) that the RFC 2253 format of X500Principal writes as OID=#hex
        this.subjectDN = readableName(cert.getSubject());
        this.issuerDN = readableName(cert.getIssuer());
        try {
            readSubject(cert.getSubject());
            Extensions extensions = cert.getExtensions();
            if (extensions != null) {
                readAlternativeNames(extensions);
                readPolicies(extensions);
                readQcStatements(extensions);
            }
        } catch (RuntimeException e) {
            LOGGER.debug("Error reading signer certificate fields", e);
        }
    }

    private static String readableName(X500Name name) {
        // a name BouncyCastle cannot read must not stop reading the other signatures
        try {
            return X500Name.getInstance(BCStyle.INSTANCE, name).toString();
        } catch (RuntimeException e) {
            LOGGER.debug("Error formatting distinguished name", e);
        }
        try {
            return name.toString();
        } catch (RuntimeException e) {
            LOGGER.debug("Error reading distinguished name", e);
            return null;
        }
    }

    private void readSubject(X500Name subject) {
        String cn = firstValue(subject, BCStyle.CN);
        if (cn != null) {
            Matcher m = CN_WITH_ID.matcher(cn);
            if (m.matches()) {
                name = m.group(1);
                String id = m.group(2);
                (id.length() == CPF_LEN ? cpfs : cnpjs).add(id);
            } else {
                name = cn;
            }
        }
        organization = firstValue(subject, BCStyle.O);
        String email = firstValue(subject, BCStyle.EmailAddress);
        if (email != null) {
            emails.add(email);
        }
    }

    private static String firstValue(X500Name name, ASN1ObjectIdentifier type) {
        RDN[] rdns = name.getRDNs(type);
        if (rdns.length == 0 || rdns[0].getFirst() == null) {
            return null;
        }
        // the raw attribute value: IETFUtils.valueToString would add RFC 4514 escapes
        // (e.g. "SILVA\, JOAO") that a search for the name would not match
        ASN1Encodable attr = rdns[0].getFirst().getValue();
        String value = (attr instanceof ASN1String ? ((ASN1String) attr).getString()
                : IETFUtils.valueToString(attr)).trim();
        return value.isEmpty() ? null : value;
    }

    private void readAlternativeNames(Extensions extensions) {
        GeneralNames names = GeneralNames.fromExtensions(extensions, Extension.subjectAlternativeName);
        if (names == null) {
            return;
        }
        // identifiers in the alternative names take precedence over the common name
        Set<String> sanCpfs = new LinkedHashSet<>();
        Set<String> sanCnpjs = new LinkedHashSet<>();
        for (GeneralName gn : names.getNames()) {
            try {
                if (gn.getTagNo() == GeneralName.rfc822Name) {
                    emails.add(((ASN1String) gn.getName()).getString());
                } else if (gn.getTagNo() == GeneralName.otherName) {
                    readIcpBrasilOtherName(X509OtherName.fromOtherName(OtherName.getInstance(gn.getName())), sanCpfs, sanCnpjs);
                }
            } catch (RuntimeException e) {
                LOGGER.debug("Error reading subject alternative name", e);
            }
        }
        if (!sanCpfs.isEmpty()) {
            cpfs.clear();
            cpfs.addAll(sanCpfs);
        }
        if (!sanCnpjs.isEmpty()) {
            cnpjs.clear();
            cnpjs.addAll(sanCnpjs);
        }
    }

    private void readIcpBrasilOtherName(X509OtherName otherName, Set<String> sanCpfs, Set<String> sanCnpjs) {
        String oid = otherName.getTypeID().getId();
        String value = otherName.getDecodedValue();
        if (value == null) {
            return;
        }
        if (otherName.hasPessoaFisicaData()) {
            if (value.length() >= PessoaFisicaDataParser.EXPECTED_MIN_TOTAL_LENGTH) {
                addIfDefined(sanCpfs, otherName.getPessoaFisicaData().get(PessoaFisicaField.CPF));
            }
        } else if (X509OtherName.OID_CNPJ.equals(oid)) {
            if (value.length() >= CNPJ_LEN) {
                addIfDefined(sanCnpjs, value.substring(0, CNPJ_LEN));
            }
        } else if (X509OtherName.OID_RESPONSAVEL_NOME.equals(oid)) {
            String responsible = value.trim();
            responsibleName = responsible.isEmpty() ? null : responsible;
        }
    }

    /** ICP-Brasil fills fields that are not defined with zeros */
    private static void addIfDefined(Set<String> target, String digits) {
        if (digits.chars().allMatch(Character::isDigit) && digits.chars().anyMatch(c -> c != '0')) {
            target.add(digits);
        }
    }

    private void readPolicies(Extensions extensions) {
        CertificatePolicies policies = CertificatePolicies.fromExtensions(extensions);
        if (policies == null) {
            return;
        }
        for (PolicyInformation info : policies.getPolicyInformation()) {
            certificatePolicies.add(info.getPolicyIdentifier().getId());
        }
    }

    private void readQcStatements(Extensions extensions) {
        Extension ext = extensions.getExtension(Extension.qCStatements);
        if (ext == null) {
            return;
        }
        ASN1Sequence statements = ASN1Sequence.getInstance(ext.getParsedValue());
        for (int i = 0; i < statements.size(); i++) {
            qcStatements.add(QCStatement.getInstance(statements.getObjectAt(i)).getStatementId().getId());
        }
    }

    public String getSubjectDN() {
        return subjectDN;
    }

    public String getIssuerDN() {
        return issuerDN;
    }

    /** common name without the ICP-Brasil ":CPF" or ":CNPJ" suffix */
    public String getName() {
        return name;
    }

    /** person responsible for an ICP-Brasil company certificate, or null */
    public String getResponsibleName() {
        return responsibleName;
    }

    public String getOrganization() {
        return organization;
    }

    public Set<String> getEmails() {
        return emails;
    }

    /** digits only; includes the CPF of the person responsible for a company certificate */
    public Set<String> getCpfs() {
        return cpfs;
    }

    /** digits only */
    public Set<String> getCnpjs() {
        return cnpjs;
    }

    public List<String> getCertificatePolicies() {
        return certificatePolicies;
    }

    public List<String> getQcStatements() {
        return qcStatements;
    }
}
