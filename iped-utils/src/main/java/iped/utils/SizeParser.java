package iped.utils;

/**
 * Parses the integer values of the configuration files, which accept the
 * suffixes K, M, G and T (powers of 1024), like "100M".
 */
public final class SizeParser {

    public static final String SUFFIXES_HINT = "Accepted suffixes are K, M, G and T (powers of 1024).";

    private SizeParser() {
    }

    /**
     * @throws NumberFormatException
     *             if the value is not an integer with an optional suffix
     * @throws ArithmeticException
     *             if the value does not fit in an int
     */
    public static int parseInt(String s) {
        long value = parseLong(s);
        if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            throw new ArithmeticException("\"" + s.trim() + "\" is out of range (the limit is " + Integer.MAX_VALUE + ").");
        }
        return (int) value;
    }

    /**
     * @throws NumberFormatException
     *             if the value is not an integer with an optional suffix
     * @throws ArithmeticException
     *             if the value does not fit in a long
     */
    public static long parseLong(String s) {
        if (s == null || s.isBlank()) {
            throw new NumberFormatException("The value is empty.");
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
        long baseValue;
        try {
            baseValue = Long.parseLong(numPart);
        } catch (NumberFormatException e) {
            throw new NumberFormatException("\"" + trimmed + "\" is not an integer.\n" + SUFFIXES_HINT);
        }
        try {
            return Math.multiplyExact(baseValue, multiplier);
        } catch (ArithmeticException e) {
            throw new ArithmeticException("\"" + trimmed + "\" is out of range.");
        }
    }
}
