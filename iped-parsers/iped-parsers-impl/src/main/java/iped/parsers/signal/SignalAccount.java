package iped.parsers.signal;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The account of the device owner, from Signal's key-value store (signal-key-value.db,
 * encrypted with the same key as signal.db). Its key_value table holds one row per
 * setting: key, value and the type of the value (KeyValueDatabase.Type).
 */
public class SignalAccount {

    private static final Logger LOGGER = LoggerFactory.getLogger(SignalAccount.class);

    // KeyValueDatabase.Type
    private static final int TYPE_BLOB = 0, TYPE_BOOLEAN = 1, TYPE_FLOAT = 2, TYPE_INTEGER = 3, TYPE_LONG = 4,
            TYPE_STRING = 5;

    // AccountValues and other SignalStore keys, the same since at least Signal 6.19
    static final String KEY_E164 = "account.e164";
    static final String KEY_ACI = "account.aci";
    static final String KEY_PNI = "account.pni";
    static final String KEY_USERNAME = "account.username";

    /** Kind of value, for display. */
    enum Kind {
        TEXT, BOOLEAN, TIME, NUMBER
    }

    /**
     * Settings reported, in report order, with the key of their label. Keys holding key
     * material (identity keys, passwords) are never reported.
     */
    static final Object[][] REPORTED = {
            { KEY_E164, "Account.Phone", Kind.TEXT },
            { KEY_USERNAME, "Account.Username", Kind.TEXT },
            { KEY_ACI, "Account.Aci", Kind.TEXT },
            { KEY_PNI, "Account.Pni", Kind.TEXT },
            { "account.is_registered", "Account.Registered", Kind.BOOLEAN },
            { "account.registered_at", "Account.RegisteredAt", Kind.TIME },
            { "registration.complete", "Account.RegistrationComplete", Kind.BOOLEAN },
            { "account.device_id", "Account.DeviceId", Kind.NUMBER },
            { "account.device_name", "Account.DeviceName", Kind.TEXT },
            { "account.has_linked_devices", "Account.HasLinkedDevices", Kind.BOOLEAN },
            { "account.fcm_enabled", "Account.FcmEnabled", Kind.BOOLEAN },
            { "kbs.pin", "Account.Pin", Kind.TEXT },
            { "kbs.opted_out", "Account.PinOptedOut", Kind.BOOLEAN },
            { "kbs.v2_lock_enabled", "Account.RegistrationLock", Kind.BOOLEAN },
            { "pin.last_successful_entry", "Account.PinLastEntry", Kind.TIME },
            { "misc.last_foreground_time", "Account.LastForeground", Kind.TIME },
            { "misc.last_profile_refresh_time", "Account.LastProfileRefresh", Kind.TIME },
            { "storage.last_sync_time", "Account.LastStorageSync", Kind.TIME },
            { "misc.server_time_offset", "Account.ServerTimeOffset", Kind.NUMBER },
            { "phoneNumberPrivacy.sharingMode", "Account.PhoneSharing", Kind.NUMBER },
            { "phoneNumberPrivacy.listingMode", "Account.PhoneListing", Kind.NUMBER },
            { "settings.link_previews", "Account.LinkPreviews", Kind.BOOLEAN },
            { "stories.disable", "Account.StoriesDisabled", Kind.BOOLEAN } };

    private final Map<String, Object> values = new LinkedHashMap<>();

    /** Reads the key_value table; returns null when the database is not a key-value store. */
    public static SignalAccount read(Connection connection, String path) {
        SignalAccount account = new SignalAccount();
        try (Statement st = connection.createStatement();
                ResultSet tables = st.executeQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='key_value'")) {
            // A store with no settings yet, or a copy missing what its write-ahead log held
            if (!tables.next())
                return null;
        } catch (SQLException e) {
            LOGGER.warn("Could not read the Signal key-value store {}: {}", path, e.getMessage());
            return null;
        }
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery("SELECT key, value, type FROM key_value")) {
            while (rs.next()) {
                String key = rs.getString(1);
                if (key == null)
                    continue;
                int type = rs.getInt(3);
                Object value;
                switch (type) {
                    case TYPE_BOOLEAN:
                        value = rs.getInt(2) == 1;
                        break;
                    case TYPE_INTEGER:
                    case TYPE_LONG:
                        value = rs.getLong(2);
                        break;
                    case TYPE_FLOAT:
                        value = rs.getDouble(2);
                        break;
                    case TYPE_STRING:
                        value = rs.getString(2);
                        break;
                    case TYPE_BLOB:
                    default:
                        // Blobs are protobufs and key material: not reported
                        continue;
                }
                if (value != null)
                    account.values.put(key, value);
            }
        } catch (SQLException e) {
            LOGGER.warn("Could not read the Signal key-value store {}: {}", path, e.getMessage());
            return null;
        }
        return account;
    }

    public String getString(String key) {
        Object v = values.get(key);
        return v instanceof String && !((String) v).isBlank() ? ((String) v).strip() : null;
    }

    public String getE164() { return getString(KEY_E164); }
    public String getAci() { return getString(KEY_ACI); }
    public String getPni() { return getString(KEY_PNI); }
    public String getUsername() { return getString(KEY_USERNAME); }

    /** Whether the store identifies the account at all. */
    public boolean isIdentified() {
        return getAci() != null || getE164() != null || getPni() != null;
    }

    /** One entry per reported setting the store holds: label key and display value. */
    public List<String[]> reportedValues() {
        List<String[]> rows = new ArrayList<>();
        for (Object[] r : REPORTED) {
            Object value = values.get(r[0]);
            if (value == null)
                continue;
            String display;
            switch ((Kind) r[2]) {
                case BOOLEAN:
                    display = SignalEvents.text(Boolean.TRUE.equals(value) ? "Yes" : "No");
                    break;
                case TIME:
                    long ms = value instanceof Long ? (Long) value : 0;
                    display = ms > 0 ? ReportGenerator.formatDateTime(new Date(ms)) : SignalEvents.text("NotSet");
                    break;
                default:
                    display = value.toString();
            }
            rows.add(new String[] { (String) r[1], display });
        }
        return rows;
    }
}
