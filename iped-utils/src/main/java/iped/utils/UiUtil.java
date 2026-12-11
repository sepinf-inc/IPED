package iped.utils;

import java.awt.Color;

import javax.swing.UIManager;

public class UiUtil {
    public static String getHexRGB(Color c) {
        return "#" + Integer.toHexString(c.getRGB() & 0xFFFFFF);
    }

    public static Color shift(Color c, int delta) {
        int r = Math.max(0, Math.min(255, c.getRed() + delta));
        int g = Math.max(0, Math.min(255, c.getGreen() + delta));
        int b = Math.max(0, Math.min(255, c.getBlue() + delta));
        return new Color(r, g, b, c.getAlpha());
    }

    public static Color mix(Color c1, Color c2, double weight) {
        if (weight < 0)
            return c2;
        if (weight > 1)
            return c1;

        int r = (int) Math.round(c1.getRed() * weight + c2.getRed() * (1 - weight));
        int g = (int) Math.round(c1.getGreen() * weight + c2.getGreen() * (1 - weight));
        int b = (int) Math.round(c1.getBlue() * weight + c2.getBlue() * (1 - weight));
        return new Color(r, g, b);
    }

    public static String getUIEmptyHtml() {
        StringBuilder sb = new StringBuilder();
        sb.append("<html><body style=\"");
        Color background = UIManager.getColor("Viewer.background");
        if (background != null) {
            sb.append("background-color:").append(getHexRGB(background)).append(";");
        }
        sb.append("\"></body></html>");
        return sb.toString();
    }

    public static String getUIHtmlStyle() {
        Color background = UIManager.getColor("Viewer.background");
        Color foreground = UIManager.getColor("Viewer.foreground");
        Color htmlLink = UIManager.getColor("Viewer.htmlLink");

        if (background == null) {
            background = Color.white;
        }
        if (foreground == null) {
            foreground = Color.black;
        }

        StringBuilder sb = new StringBuilder();
        sb.append("data:,.ipedtheme { ");
        sb.append("background-color:").append(getHexRGB(background)).append(" !important;");
        sb.append("color:").append(getHexRGB(foreground)).append(" !important;");
        sb.append("}");

        if (htmlLink != null) {
            sb.append(" .ipedtheme a:link, a:visited {color:").append(getHexRGB(htmlLink)).append(" !important;}");
        }
        return sb.toString();
    }
}
