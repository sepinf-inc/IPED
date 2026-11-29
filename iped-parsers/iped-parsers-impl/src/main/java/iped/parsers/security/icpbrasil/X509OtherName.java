package iped.parsers.security.icpbrasil;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import javax.annotation.Nonnull;

import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.builder.ToStringBuilder;
import org.bouncycastle.asn1.ASN1Encodable;
import org.bouncycastle.asn1.ASN1ObjectIdentifier;
import org.bouncycastle.asn1.ASN1OctetString;
import org.bouncycastle.asn1.ASN1String;
import org.bouncycastle.asn1.ASN1TaggedObject;
import org.bouncycastle.asn1.x500.DirectoryString;
import org.bouncycastle.asn1.x509.OtherName;
import org.bouncycastle.util.encoders.Hex;

import iped.parsers.security.icpbrasil.PessoaFisicaDataParser.PessoaFisicaField;

public class X509OtherName extends OtherName {

    /**
     * https://www.gov.br/iti/pt-br/central-de-conteudo/doc-icp-04-01-versao-3-3-atribuicao-de-oid-na-icp-brasil-pdf
     */
    private static final ASN1ObjectIdentifier OTHER_NAME_ATTRIBUTES = new ASN1ObjectIdentifier("2.16.76.1");

    /** Natural person data of the certificate holder: birth date, CPF, PIS/PASEP, RG and its issuer */
    public static final String OID_PESSOA_FISICA = "2.16.76.1.3.1";
    /** Name of the person responsible for a company certificate */
    public static final String OID_RESPONSAVEL_NOME = "2.16.76.1.3.2";
    /** CNPJ of a company certificate */
    public static final String OID_CNPJ = "2.16.76.1.3.3";
    /** Natural person data of the person responsible for a company certificate, same layout as {@link #OID_PESSOA_FISICA} */
    public static final String OID_RESPONSAVEL_DADOS = "2.16.76.1.3.4";

    public String decodedValue;

    private X509OtherName(OtherName other, String decodedValue) {
        super(other.getTypeID(), other.getValue());
        this.decodedValue = decodedValue;
    }

    public String getDecodedValue() {
        return decodedValue;
    }

    public boolean isICPBrasil() {
        return getTypeID().on(OTHER_NAME_ATTRIBUTES);
    }

    public boolean hasPessoaFisicaData() {
        return StringUtils.equalsAny(getTypeID().getId(), OID_PESSOA_FISICA, OID_RESPONSAVEL_DADOS);
    }

    public Map<PessoaFisicaField, String> getPessoaFisicaData() {
        if (!hasPessoaFisicaData()) {
            throw new IllegalStateException("check hasPessoaFisicaData() before");
        }
        return PessoaFisicaDataParser.parseDadosPessoaFisica(decodedValue);
    }

    @Override
    public String toString() {
        return ToStringBuilder.reflectionToString(this);
    }

    @Nonnull
    public static X509OtherName fromByteArray(byte[] otherNameBytes) {

        ASN1TaggedObject taggedValue = ASN1TaggedObject.getInstance(otherNameBytes);

        if (taggedValue.getTagNo() != 0) {
            throw new IllegalArgumentException(
                    "OtherName value part must be explicitly tagged with context-specific tag 0. Found tag: " + taggedValue.getTagNo());
        }

        OtherName otherName = OtherName.getInstance(taggedValue.getBaseObject());

        if (otherName == null) {
            throw new IllegalArgumentException("taggedValue.getBaseObject() not valid");
        }

        return fromOtherName(otherName);
    }

    /**
     * Decodes the value of an OtherName, as the ones of the subject alternative names of a certificate.
     */
    @Nonnull
    public static X509OtherName fromOtherName(OtherName otherName) {

        ASN1Encodable valuePrimitive = otherName.getValue();
        String valueString;
        try {
            valueString = DirectoryString.getInstance(valuePrimitive).getString();
        } catch (Exception e) {

            if (valuePrimitive instanceof ASN1String) {
                valueString = ((ASN1String) valuePrimitive).getString();
            } else if (valuePrimitive instanceof ASN1OctetString) {
                valueString = new String(((ASN1OctetString) valuePrimitive).getOctets(), StandardCharsets.UTF_8);
            } else {
                try {
                    valueString = Hex.toHexString(valuePrimitive.toASN1Primitive().getEncoded());
                } catch (IOException ioe) {
                    throw new IllegalArgumentException("otherName value not encodable", ioe);
                }
            }
        }

        // value containing only zeros are not defined
        if (StringUtils.containsOnly(valueString, '0')) {
            valueString = null;
        }

        return new X509OtherName(otherName, valueString);
    }

}