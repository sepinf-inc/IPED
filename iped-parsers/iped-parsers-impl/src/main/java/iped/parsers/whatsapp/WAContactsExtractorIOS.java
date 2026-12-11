package iped.parsers.whatsapp;

import static iped.parsers.util.ChatUtil.nullToEmpty;

import java.io.File;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import fqlite.base.SqliteRow;
import iped.parsers.sqlite.SQLiteRecordValidator;
import iped.parsers.sqlite.SQLiteUndelete;
import iped.parsers.sqlite.SQLiteUndeleteTable;
import iped.parsers.util.ChatUtil;

public abstract class WAContactsExtractorIOS extends WAContactsExtractor {
    
    private static Logger logger = LoggerFactory.getLogger(WAContactsExtractorIOS.class);

    private static final String SELECT_CONTACT_NAMES = "SELECT * FROM ZWAADDRESSBOOKCONTACT WHERE ZWHATSAPPID IS NOT NULL";

    private static final String SELECT_CONTACT_NAMES_1 = "SELECT * FROM ZWAPHONE "
            + "LEFT JOIN ZWACONTACT ON ZWAPHONE.ZCONTACT = ZWACONTACT.Z_PK "
            + "LEFT JOIN ZWASTATUS ON ZWAPHONE.Z_PK = ZWASTATUS.ZPHONE";

    public WAContactsExtractorIOS(File database, WAContactsDirectory directory, boolean recoverDeletedRecords) {
        super(database, directory, recoverDeletedRecords);
    }

    protected abstract Connection getConnection() throws SQLException;

    @Override
    public void extractContactList() throws WAExtractorException {
        
        SQLiteUndeleteTable undeletedContactsTable = null;
        
        if (recoverDeletedRecords) {
            try {
                SQLiteUndelete undelete = new SQLiteUndelete(databaseFile.toPath());
                undelete.addTableToRecover("ZWAADDRESSBOOKCONTACT");
                undelete.addRecordValidator("ZWAADDRESSBOOKCONTACT", new WAIOSContactValidator());
                undeletedContactsTable = undelete.undeleteData().get("ZWAADDRESSBOOKCONTACT");
            } catch (Exception e) {
                logger.warn("Error recovering deleted records from IOS WhatsApp Contacts Database", e);
            }
        }
        
        try (Connection conn = getConnection(); Statement stmt = conn.createStatement()) {

            ResultSet rs;
            try {
                rs = stmt.executeQuery(SELECT_CONTACT_NAMES);

            } catch (SQLException ex) {
                rs = stmt.executeQuery(SELECT_CONTACT_NAMES_1);
            }

            while (rs.next()) {
                String id = getString(rs, "ZWHATSAPPID");
                if (!id.endsWith(WAContact.waSuffix)) {
                    id += WAContact.waSuffix;
                }
                WAContact c = directory.getContact(id);
                c.setWaName(getString(rs, "ZHIGHLIGHTEDNAME"));
                c.setDisplayName(getString(rs, "ZFULLNAME"));
                c.setNickName(getString(rs, "ZNICKNAME"));
                String given_name = getString(rs, "ZGIVENNAME");
                if (given_name == null)
                    given_name = getString(rs, "ZFIRSTNAME");
                c.setGivenName(given_name);
                String status = getString(rs, "ZABOUTTEXT");
                if (status == null)
                    status = getString(rs, "ZTEXT");
                c.setStatus(status);
            }

        } catch (SQLException ex) {
            throw new WAExtractorException(ex);
        }
        
        if (undeletedContactsTable != null) {
            for (var row : undeletedContactsTable.getTableRows()) {
                var id = row.getTextValue("ZWHATSAPPID");
                if (!id.endsWith(WAContact.waSuffix)) {
                    id += WAContact.waSuffix;
                }

                // Only recover contact if it does not exist already
                if (!directory.hasContact(ChatUtil.getNameFromId(id))) {
                    WAContact c = directory.getContact(id);
                    c.setWaName(nullToEmpty(row.getTextValue("ZHIGHLIGHTEDNAME")));
                    c.setDisplayName(nullToEmpty(row.getTextValue("ZFULLNAME")));
                    c.setNickName(nullToEmpty(row.getTextValue("ZNICKNAME")));
                    String given_name = row.getTextValue("ZGIVENNAME");
                    if (given_name == null) {
                        given_name = row.getTextValue("ZFIRSTNAME");
                    }
                    c.setGivenName(nullToEmpty(given_name));
                    String status = row.getTextValue("ZABOUTTEXT");
                    if (status == null) {
                        status = row.getTextValue("ZTEXT");
                    }
                    c.setStatus(nullToEmpty(status));
                    c.setDeleted(true);
                }
            }
        }
    }

    private static class WAIOSContactValidator implements SQLiteRecordValidator {

        @Override
        public boolean validateRecord(SqliteRow row) {
            try {
                String jid = row.getTextValue("ZWHATSAPPID");
                return !row.isTruncated() && WAContact.isValidJid(jid);
            } catch (Exception e) {}
            return false;
        }
    }
}
