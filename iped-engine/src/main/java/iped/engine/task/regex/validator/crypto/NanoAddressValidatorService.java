package iped.engine.task.regex.validator.crypto;

import java.io.File;
import java.math.BigInteger;
import java.util.Arrays;
import java.util.List;

import org.bouncycastle.crypto.digests.Blake2bDigest;

import iped.engine.task.regex.BasicAbstractRegexValidatorService;

/**
 * Validate Nano (XNO) account addresses: "nano_" (or the legacy "xrb_")
 * followed by 60 characters of Nano's base32 alphabet. The first 52 encode the
 * 256 bit public key (with 4 leading zero bits), the last 8 a 40 bit BLAKE2b
 * checksum of the public key, stored byte-reversed.
 *
 * @see <a href=
 *      "https://docs.nano.org/integration-guides/the-basics/#account-public-address">Nano
 *      account public address</a>
 */
public class NanoAddressValidatorService extends BasicAbstractRegexValidatorService {

    private static final String ALPHABET = "13456789abcdefghijkmnopqrstuwxyz";
    private static final int CHECKSUM_BYTES = 5;

    @Override
    public void init(File confDir) {
        // Nothing to do.
    }

    @Override
    public List<String> getRegexNames() {
        return Arrays.asList("CRYPTOCOIN_NANO");
    }

    @Override
    protected boolean validate(String hit) {
        return validateNanoAddress(hit);
    }

    public boolean validateNanoAddress(String addr) {
        if (addr == null) {
            return false;
        }
        String body;
        if (addr.startsWith("nano_")) {
            body = addr.substring(5);
        } else if (addr.startsWith("xrb_")) {
            body = addr.substring(4);
        } else {
            return false;
        }
        if (body.length() != 60 || (body.charAt(0) != '1' && body.charAt(0) != '3')) {
            return false;
        }
        BigInteger key = decode(body.substring(0, 52));
        BigInteger checksum = decode(body.substring(52));
        if (key == null || checksum == null || key.bitLength() > 256) {
            return false;
        }
        byte[] publicKey = toBytes(key, 32);
        Blake2bDigest blake2b = new Blake2bDigest(CHECKSUM_BYTES * 8);
        blake2b.update(publicKey, 0, publicKey.length);
        byte[] hash = new byte[CHECKSUM_BYTES];
        blake2b.doFinal(hash, 0);
        byte[] expected = toBytes(checksum, CHECKSUM_BYTES);
        for (int i = 0; i < CHECKSUM_BYTES; i++) {
            if (hash[i] != expected[CHECKSUM_BYTES - 1 - i]) {
                return false;
            }
        }
        return true;
    }

    private static BigInteger decode(String chars) {
        BigInteger value = BigInteger.ZERO;
        for (int i = 0; i < chars.length(); i++) {
            int digit = ALPHABET.indexOf(chars.charAt(i));
            if (digit < 0) {
                return null;
            }
            value = value.shiftLeft(5).or(BigInteger.valueOf(digit));
        }
        return value;
    }

    private static byte[] toBytes(BigInteger value, int length) {
        byte[] raw = value.toByteArray();
        byte[] out = new byte[length];
        int copy = Math.min(raw.length, length);
        System.arraycopy(raw, raw.length - copy, out, length - copy, copy);
        return out;
    }

}
