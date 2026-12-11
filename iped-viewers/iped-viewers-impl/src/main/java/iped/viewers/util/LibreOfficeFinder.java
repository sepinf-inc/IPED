package iped.viewers.util;

import java.io.File;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import ag.ion.bion.officelayer.application.IApplicationAssistant;
import ag.ion.bion.officelayer.application.ILazyApplicationInfo;
import ag.ion.bion.officelayer.internal.application.ApplicationAssistant;

public class LibreOfficeFinder {

    private static Logger LOGGER = LoggerFactory.getLogger(LibreOfficeFinder.class);

    private static final String targetName = "libreoffice6";

    private static File winPathLO = getWinLOTarget();

    private static String libreofficeZip = "tools/libreoffice.zip";

    private static File baseDir;

    private static String detectedPath = null;

    private static File getWinLOTarget() {
        String userHome = System.getProperty("user.home");
        File path = new File(userHome + "/.iped/" + targetName);
        if (!path.exists()) {
            path = new File(userHome + "/AppData/Local/iped/" + targetName);
        }
        return path;
    }

    public LibreOfficeFinder(File baseFolder) {
        baseDir = baseFolder;
    }

    public String getLOPath(boolean isNogui) {
        if (detectedPath == null) {
            detectedPath = System.getProperty("libreOfficePath");
            if (detectedPath != null)
                return detectedPath;

            if (!System.getProperty("os.name").startsWith("Windows")) {
                try {
                    IApplicationAssistant ass = new ApplicationAssistant(null);
                    ILazyApplicationInfo[] ila = ass.getLocalApplications();
                    if (ila.length != 0) {
                        LOGGER.info("Detected LibreOffice {} {}", ila[0].getMajorVersion(), ila[0].getHome());
                        if (ila[0].getMajorVersion() > 6) {
                            LOGGER.error("LibreOffice {} not tested!", ila[0].getMajorVersion());
                        }
                        detectedPath = ila[0].getHome();
                    }

                } catch (Exception e1) {
                    e1.printStackTrace();
                }
            } else {
                File compressedLO = new File(baseDir, libreofficeZip);

                if (winPathLO.exists() || compressedLO.exists()) {
                    LOExtractor extractor = new LOExtractor(compressedLO, winPathLO);
                    if (extractor.decompressLO(isNogui))
                        detectedPath = winPathLO.getAbsolutePath();
                }
            }
            if (detectedPath != null)
                System.setProperty("libreOfficePath", detectedPath);
        }
        return detectedPath;
    }

}
