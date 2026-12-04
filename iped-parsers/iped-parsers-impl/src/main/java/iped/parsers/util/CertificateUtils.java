package iped.parsers.util;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.Key;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.interfaces.DSAKey;
import java.security.interfaces.ECKey;
import java.security.interfaces.RSAKey;
import java.security.interfaces.RSAPrivateCrtKey;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.security.auth.x500.X500Principal;

import org.bouncycastle.asn1.ASN1Encoding;
import org.bouncycastle.asn1.ASN1ObjectIdentifier;
import org.bouncycastle.asn1.ASN1Primitive;
import org.bouncycastle.asn1.edec.EdECObjectIdentifiers;
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers;
import org.bouncycastle.asn1.pkcs.RSAPublicKey;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.AlgorithmIdentifier;
import org.bouncycastle.asn1.x509.ExtendedKeyUsage;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.KeyPurposeId;
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo;
import org.bouncycastle.asn1.x9.ECNamedCurveTable;
import org.bouncycastle.asn1.x9.X962Parameters;
import org.bouncycastle.asn1.x9.X9ObjectIdentifiers;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.jce.spec.ECParameterSpec;
import org.bouncycastle.operator.AlgorithmNameFinder;
import org.bouncycastle.operator.DefaultAlgorithmNameFinder;
import org.bouncycastle.util.encoders.Hex;

public class CertificateUtils {

    private static final AlgorithmNameFinder ALGORITHM_NAME_FINDER = new DefaultAlgorithmNameFinder();

    // Names of algorithms not known by BouncyCastle AlgorithmNameFinder
    private static final Map<ASN1ObjectIdentifier, String> algorithmNameMap = new HashMap<>();

    // A map for KeyPurposeId OIDs to human-readable names
    private static final Map<KeyPurposeId, String> keyPurposeIdMap = new HashMap<>();

    // Names of the bits of the KeyUsage extension, in order
    private static final String[] KEY_USAGE_NAMES = { "Digital Signature", "Non Repudiation", "Key Encipherment", "Data Encipherment", "Key Agreement",
            "Certificate Signing", "CRL Signing", "Encipher Only", "Decipher Only" };

    static {
        algorithmNameMap.put(PKCSObjectIdentifiers.rsaEncryption, "RSA");
        algorithmNameMap.put(X9ObjectIdentifiers.id_ecPublicKey, "EC");
        algorithmNameMap.put(X9ObjectIdentifiers.id_dsa, "DSA");
        algorithmNameMap.put(X9ObjectIdentifiers.dhpublicnumber, "DH");
        algorithmNameMap.put(PKCSObjectIdentifiers.dhKeyAgreement, "DH");
        algorithmNameMap.put(EdECObjectIdentifiers.id_Ed25519, "Ed25519");
        algorithmNameMap.put(EdECObjectIdentifiers.id_Ed448, "Ed448");
        algorithmNameMap.put(EdECObjectIdentifiers.id_X25519, "X25519");
        algorithmNameMap.put(EdECObjectIdentifiers.id_X448, "X448");
        algorithmNameMap.put(PKCSObjectIdentifiers.id_PBES2, "PBES2");
        // proprietary key protection algorithms of JKS and JCEKS keystores
        algorithmNameMap.put(new ASN1ObjectIdentifier("1.3.6.1.4.1.42.2.17.1.1"), "JKS Key Protector");
        algorithmNameMap.put(new ASN1ObjectIdentifier("1.3.6.1.4.1.42.2.19.1"), "PBEWithMD5AndTripleDES (JCEKS)");
        algorithmNameMap.put(PKCSObjectIdentifiers.pbeWithSHAAnd128BitRC4, "PBEWithSHAAnd128BitRC4");
        algorithmNameMap.put(PKCSObjectIdentifiers.pbeWithSHAAnd40BitRC4, "PBEWithSHAAnd40BitRC4");
        algorithmNameMap.put(PKCSObjectIdentifiers.pbeWithSHAAnd3_KeyTripleDES_CBC, "PBEWithSHAAnd3-KeyTripleDES-CBC");
        algorithmNameMap.put(PKCSObjectIdentifiers.pbeWithSHAAnd2_KeyTripleDES_CBC, "PBEWithSHAAnd2-KeyTripleDES-CBC");
        algorithmNameMap.put(PKCSObjectIdentifiers.pbeWithSHAAnd128BitRC2_CBC, "PBEWithSHAAnd128BitRC2-CBC");
        algorithmNameMap.put(PKCSObjectIdentifiers.pbeWithSHAAnd40BitRC2_CBC, "PBEWithSHAAnd40BitRC2-CBC");
        algorithmNameMap.put(PKCSObjectIdentifiers.pbeWithMD5AndDES_CBC, "PBEWithMD5AndDES-CBC");
        algorithmNameMap.put(PKCSObjectIdentifiers.pbeWithSHA1AndDES_CBC, "PBEWithSHA1AndDES-CBC");

        keyPurposeIdMap.put(KeyPurposeId.id_kp_serverAuth, "TLS Web Server Authentication");
        keyPurposeIdMap.put(KeyPurposeId.id_kp_clientAuth, "TLS Web Client Authentication");
        keyPurposeIdMap.put(KeyPurposeId.id_kp_codeSigning, "Code Signing");
        keyPurposeIdMap.put(KeyPurposeId.id_kp_emailProtection, "Email Protection");
        keyPurposeIdMap.put(KeyPurposeId.id_kp_ipsecEndSystem, "IPsec End System");
        keyPurposeIdMap.put(KeyPurposeId.id_kp_ipsecTunnel, "IPsec Tunnel");
        keyPurposeIdMap.put(KeyPurposeId.id_kp_ipsecUser, "IPsec User");
        keyPurposeIdMap.put(KeyPurposeId.id_kp_timeStamping, "Time Stamping");
        keyPurposeIdMap.put(KeyPurposeId.id_kp_OCSPSigning, "OCSP Signing");
        keyPurposeIdMap.put(KeyPurposeId.id_kp_dvcs, "Data Validation and Certification Server (DVCS)");
        keyPurposeIdMap.put(KeyPurposeId.id_kp_sbgpCertAAServerAuth, "SBGP Cert AA Server Authentication");
        keyPurposeIdMap.put(KeyPurposeId.id_kp_scvp_responder, "SCVP Responder");
        keyPurposeIdMap.put(KeyPurposeId.id_kp_eapOverPPP, "EAP over PPP");
        keyPurposeIdMap.put(KeyPurposeId.id_kp_eapOverLAN, "EAP over LAN");
        keyPurposeIdMap.put(KeyPurposeId.id_kp_scvpServer, "SCVP Server");
        keyPurposeIdMap.put(KeyPurposeId.id_kp_scvpClient, "SCVP Client");
        keyPurposeIdMap.put(KeyPurposeId.id_kp_ipsecIKE, "IPsec Internet Key Exchange (IKE)");
        keyPurposeIdMap.put(KeyPurposeId.id_kp_capwapAC, "CAPWAP Access Controller");
        keyPurposeIdMap.put(KeyPurposeId.id_kp_capwapWTP, "CAPWAP Wireless Termination Point");
        keyPurposeIdMap.put(KeyPurposeId.anyExtendedKeyUsage, "Any Extended Key Usage");
    }

    /**
     * @return the bytes as an upper case hexadecimal string, or null if the input is null
     */
    public static String toHex(byte[] bytes) {
        return bytes != null ? Hex.toHexString(bytes).toUpperCase() : null;
    }

    /**
     * @return the digest of the data as an upper case hexadecimal string
     */
    public static String digestHex(String algorithm, byte[] data) {
        try {
            return toHex(MessageDigest.getInstance(algorithm).digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Identifier of a name, used to match the issuer of an object with the subject of a certificate.
     *
     * @return the SHA-1 of the canonical form of the name, so names that differ only in the string type, case or spaces
     *         of their values have the same hash. If the name has no canonical form, the SHA-1 of its DER encoding.
     *         Null if the name is null or can not be encoded.
     */
    public static String getNameHash(X500Name name) {
        // empty names do not identify anything
        if (name == null || name.getRDNs().length == 0) {
            return null;
        }
        try {
            byte[] encoded = name.getEncoded(ASN1Encoding.DER);
            try {
                String canonical = new X500Principal(encoded).getName(X500Principal.CANONICAL);
                return digestHex("SHA-1", canonical.getBytes(StandardCharsets.UTF_8));
            } catch (RuntimeException e) {
                return digestHex("SHA-1", encoded);
            }
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /**
     * @return the name of the algorithm or its OID if the name is not known
     */
    public static String getAlgorithmName(ASN1ObjectIdentifier oid) {
        if (oid == null) {
            return null;
        }
        String name = algorithmNameMap.get(oid);
        if (name != null) {
            return name;
        }
        return ALGORITHM_NAME_FINDER.hasAlgorithmName(oid) ? ALGORITHM_NAME_FINDER.getAlgorithmName(oid) : oid.getId();
    }

    /**
     * Identifier of a public key, used to relate certificates, requests and keys that share the same key pair. It is the
     * SHA-1 of the public key bits, the same value normally used in the SubjectKeyIdentifier extension (RFC 5280, 4.2.1.2).
     *
     * @return the identifier as an upper case hexadecimal string, or null if it can not be computed
     */
    public static String getPublicKeyId(SubjectPublicKeyInfo spki) {
        try {
            return digestHex("SHA-1", spki.getPublicKeyData().getBytes());
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * Same as {@link #getPublicKeyId(SubjectPublicKeyInfo)}, deriving the public key from the private key.
     *
     * @return the identifier or null if the public key can not be derived from the private key
     */
    public static String getPublicKeyId(PrivateKey key) {
        try {
            if (key instanceof RSAPrivateCrtKey) {
                RSAPrivateCrtKey rsaKey = (RSAPrivateCrtKey) key;
                return digestHex("SHA-1", new RSAPublicKey(rsaKey.getModulus(), rsaKey.getPublicExponent()).getEncoded());
            }
            if (key instanceof org.bouncycastle.jce.interfaces.ECPrivateKey) {
                org.bouncycastle.jce.interfaces.ECPrivateKey ecKey = (org.bouncycastle.jce.interfaces.ECPrivateKey) key;
                ECParameterSpec spec = ecKey.getParameters();
                if (spec != null) {
                    return digestHex("SHA-1", spec.getG().multiply(ecKey.getD()).normalize().getEncoded(false));
                }
            }
        } catch (Exception e) {
            // public key can not be derived
        }
        return null;
    }

    /**
     * @return the size of the key in bits, or -1 if it is not known
     */
    public static int getKeySize(Key key) {
        try {
            if (key instanceof RSAKey) {
                return ((RSAKey) key).getModulus().bitLength();
            }
            if (key instanceof DSAKey && ((DSAKey) key).getParams() != null) {
                return ((DSAKey) key).getParams().getP().bitLength();
            }
            if (key instanceof ECKey && ((ECKey) key).getParams() != null) {
                return ((ECKey) key).getParams().getOrder().bitLength();
            }
        } catch (RuntimeException e) {
            // malformed key
        }
        return -1;
    }

    public static String getECCurveName(X509CertificateHolder holder) {
        return getECCurveName(holder.getSubjectPublicKeyInfo().getAlgorithm());
    }

    /**
     * @return the name of the curve of an EC key algorithm, or null if the algorithm has no curve parameters
     */
    public static String getECCurveName(AlgorithmIdentifier algorithm) {
        try {
            if (!X9ObjectIdentifiers.id_ecPublicKey.equals(algorithm.getAlgorithm()) || algorithm.getParameters() == null) {
                return null;
            }
            ASN1Primitive params = algorithm.getParameters().toASN1Primitive();
            X962Parameters x962Params = X962Parameters.getInstance(params);

            if (x962Params.isNamedCurve()) {
                ASN1ObjectIdentifier curveOid = ASN1ObjectIdentifier.getInstance(x962Params.getParameters());

                // Try to resolve name
                String name = ECNamedCurveTable.getName(curveOid);
                return name != null ? name : curveOid.getId(); // fallback to OID string
            } else {
                return "explicit parameters";
            }
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * @param keyUsage the bits of the KeyUsage extension, as returned by X509Certificate.getKeyUsage()
     */
    public static List<String> getKeyUsageStrings(boolean[] keyUsage) {
        List<String> keyUsages = new ArrayList<>();
        if (keyUsage != null) {
            for (int i = 0; i < keyUsage.length && i < KEY_USAGE_NAMES.length; i++) {
                if (keyUsage[i]) {
                    keyUsages.add(KEY_USAGE_NAMES[i]);
                }
            }
        }
        return keyUsages;
    }

    public static List<String> getExtendedKeyUsageStrings(X509CertificateHolder certHolder) {
        List<String> extendedKeyUsages = new ArrayList<>();

        Extension extendedKeyUsageExtension = certHolder.getExtension(Extension.extendedKeyUsage);
        if (extendedKeyUsageExtension != null) {
            ExtendedKeyUsage eku;
            try {
                eku = ExtendedKeyUsage.getInstance(extendedKeyUsageExtension.getParsedValue());
            } catch (RuntimeException e) {
                // malformed extension (e.g. empty sequence)
                return extendedKeyUsages;
            }
            KeyPurposeId[] usages = eku.getUsages();
            for (KeyPurposeId keyPurposeId : usages) {
                String name = keyPurposeIdMap.get(keyPurposeId);
                if (name != null) {
                    extendedKeyUsages.add(name);
                } else {
                    // If not in our map, add the OID string itself
                    extendedKeyUsages.add(keyPurposeId.getId());
                }
            }
        }
        return extendedKeyUsages;
    }
}
