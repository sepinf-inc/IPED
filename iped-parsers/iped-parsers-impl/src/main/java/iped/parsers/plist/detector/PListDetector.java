package iped.parsers.plist.detector;

import java.io.IOException;

import org.apache.commons.lang3.StringUtils;
import org.apache.tika.detect.apple.BPListDetector;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.ParseContext;

import com.dd.plist.NSDictionary;
import com.dd.plist.NSObject;
import com.dd.plist.NSString;


/**
 * Detector of binary property lists: the one of Tika, plus the types that IPED
 * tells apart by the keys of the root dictionary.
 */
public class PListDetector extends BPListDetector {

  private static final long serialVersionUID = 1L;

  public static MediaType WA_USER_PLIST = MediaType.application("x-whatsapp-user-plist");
  public static MediaType THREEMA_USER_PLIST = MediaType.application("x-threema-user-plist");
  public static MediaType NSKEYEDARCHIVER_PLIST = MediaType.application("x-apple-nskeyedarchiver");
  public static MediaType CAAR_PLIST = MediaType.application("x-plist-caar");

    public static MediaType detectOnDict(NSDictionary dict, Metadata metadata) {

        MediaType type = BPListDetector.detectOnKeys(dict.keySet());
        if (!BPListDetector.BPLIST.equals(type)) {
            return type;
        }

        if ((dict.containsKey("OwnJabberID") || dict.containsKey("LastOwnJabberID")) && (dict.containsKey("OwnPhoneNumber") || dict.containsKey("FullUserName"))) {
            return WA_USER_PLIST;
        } else if (dict.containsKey("Threema device ID")) {
            return THREEMA_USER_PLIST;
        } else if (isCAAR(metadata)) {
            return CAAR_PLIST;
        } else if (isNSKeyedArchiver(dict)) {
            return NSKEYEDARCHIVER_PLIST;
        }
        return BPListDetector.BPLIST;
    }

    public static boolean isNSKeyedArchiver(NSDictionary dict) {
        NSObject archiver = dict.get("$archiver");
        if (archiver instanceof NSString) {
            if (archiver.toString().equalsIgnoreCase("NSKeyedArchiver")) {
                return true;
            }
        }
        return false;
    }

    public static boolean isCAAR(Metadata metadata) {
        String ext = StringUtils.substringAfterLast(metadata.get(TikaCoreProperties.RESOURCE_NAME_KEY), ".");
        return "caar".equals(ext);
    }

    /**
     * Detects a binary property list as Tika does and, when its root is a
     * dictionary, looks for the types known by IPED.
     */
    @Override
    public MediaType detect(TikaInputStream input, Metadata metadata, ParseContext parseContext) throws IOException {
        MediaType type = super.detect(input, metadata, parseContext);
        // any other type means that the root object was parsed and kept in the stream
        if (!MediaType.OCTET_STREAM.equals(type) && input.getOpenContainer() instanceof NSDictionary) {
            return detectOnDict((NSDictionary) input.getOpenContainer(), metadata);
        }
        return type;
    }
}
