package iped.engine.util;

public final class SizeParser {
    private SizeParser() {
    }

    public static int parseInt(String s) {
        return Math.toIntExact(parseLong(s));
    }

    public static long parseLong(String s) {
        if (s == null || s.isBlank()) {
            throw new NumberFormatException("Input string is null or empty");
        }
        String trimmed = s.trim();
        char lastChar = trimmed.charAt(trimmed.length() - 1);
        long multiplier = switch (Character.toLowerCase(lastChar)) {
            case 'k' -> 1024L;
            case 'm' -> 1024L * 1024L;
            case 'g' -> 1024L * 1024L * 1024L;
            case 't' -> 1024L * 1024L * 1024L * 1024L;
            default -> 1L;
        };
        String numPart = multiplier == 1L ? trimmed : trimmed.substring(0, trimmed.length() - 1).trim();
        long baseValue = Long.parseLong(numPart);
        return Math.multiplyExact(baseValue, multiplier);
    }
}
