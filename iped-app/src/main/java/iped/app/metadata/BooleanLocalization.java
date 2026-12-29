package iped.app.metadata;

import iped.utils.Messages;

public final class BooleanLocalization {
    private BooleanLocalization() {
    }

    public static String localize(String value) {
        if ("true".equalsIgnoreCase(value)) {
            return Messages.getString("Boolean.True");
        }
        if ("false".equalsIgnoreCase(value)) {
            return Messages.getString("Boolean.False");
        }
        return value;
    }
}
