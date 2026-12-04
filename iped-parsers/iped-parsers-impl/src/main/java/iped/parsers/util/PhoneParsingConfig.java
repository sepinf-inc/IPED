package iped.parsers.util;

import org.apache.commons.lang3.StringUtils;

import iped.data.IItemReader;
import iped.properties.BasicProps;
import iped.properties.ExtraProperties;
import iped.search.IItemSearcher;

public class PhoneParsingConfig {

    public static final String PHONE_PARSERS_KEY = "iped.phoneParsersKey";
    public static final String PHONE_PARSERS_VAL_EXTERNAL = "iped.PhoneParsers.external";

    private static String ufdrSourceReaderName = null;

    public static final void enableExternalPhoneParsersOnly() {
        System.setProperty(PHONE_PARSERS_KEY, PHONE_PARSERS_VAL_EXTERNAL);
    }

    public static final boolean isExternalPhoneParsersOnly() {
        return PHONE_PARSERS_VAL_EXTERNAL.equals(System.getProperty(PHONE_PARSERS_KEY));
    }

    public static final void setUfdrReaderName(String ufdrReaderName) {
        ufdrSourceReaderName = ufdrReaderName;
    }

    public static final boolean isFromUfdrDatasourceReader(IItemReader item) {
        return item != null && ufdrSourceReaderName != null
                && ufdrSourceReaderName.equals(item.getExtraAttribute(ExtraProperties.DATASOURCE_READER));
    }

    /**
     * Tells if the given encrypted file from an UFDR was already decrypted by UFED.
     * UFED exports the decrypted content below the path of the encrypted file, e.g.
     * ".../msgstore.db.crypt14/msgstore.db" or ".../signal.db/signal.db.decrypted", so the
     * UFDR reader creates a folder with the same path of the encrypted file to hold it. The
     * folder is searched for instead of the decrypted file because the latter may not be
     * indexed yet, decrypted databases wait in a later processing queue.
     */
    public static boolean isDecryptedByUfed(IItemReader item, IItemSearcher searcher) {
        if (searcher == null || !isFromUfdrDatasourceReader(item) || StringUtils.isBlank(item.getName())) {
            return false;
        }
        String query = BasicProps.NAME + ":\"" + searcher.escapeQuery(item.getName()) + "\" AND " + BasicProps.ISDIR + ":true";
        for (IItemReader folder : Util.getItems(query, searcher)) {
            if (item.getPath().equals(folder.getPath())) {
                return true;
            }
        }
        return false;
    }

}
