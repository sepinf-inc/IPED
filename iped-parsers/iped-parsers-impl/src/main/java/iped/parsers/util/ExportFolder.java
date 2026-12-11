package iped.parsers.util;

public class ExportFolder {

    public static String getExportPath() {
        return System.getProperty("iped.exportFolder", "");
    }

    public static void setExportPath(String exportPath) {
        System.setProperty("iped.exportFolder", exportPath);
    }

}
