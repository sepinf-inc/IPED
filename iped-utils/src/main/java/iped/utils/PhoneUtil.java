package iped.utils;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class PhoneUtil {

    // raw format: group 1 = "+55DD" (the + is optional), group 2 = 8 digits
    private static final Pattern OLD_BR_MOBILE_RAW = Pattern.compile("(\\+?55\\d{2})([7-9]\\d{7})");

    private static final Pattern OLD_BR_MOBILE_FORMATTED = Pattern
            .compile("(\\+55 \\d\\d )([7-9]\\d{3}\\-\\d{4})");

    /**
     * Returns the phone number with the Brazilian mobile ninth digit added, or null
     * if the number is not an old (8-digit) Brazilian mobile number.
     */
    public static String addBrazilianNinthDigit(String phone) {
        if (phone == null) {
            return null;
        }

        for (Pattern pattern : new Pattern[] { OLD_BR_MOBILE_RAW, OLD_BR_MOBILE_FORMATTED }) {
            Matcher m = pattern.matcher(phone);
            if (m.matches()) {
                return m.group(1) + "9" + m.group(2);
            }
        }
        return null;
    }
}
