package iped.parsers.skype;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Hashtable;
import java.util.List;

import org.apache.commons.lang3.ArrayUtils;

import iped.data.IItemReader;
import iped.properties.BasicProps;
import iped.search.IItemSearcher;
import iped.utils.IOUtil;

/**
 * Classe de persistência (apenas leitura) para acesso aos dados no banco de
 * dados SQLLite main.db.
 *
 * @author Patrick Dalla Bernardina patrick.pdb@pf.gov.br
 */

public class SkypeSqlite implements SkypeStorage {

    private static final String STORAGE_DB_PATH = "/media_messaging/storage_db/asyncdb/storage_db.db";
    private static final String CACHE_DB_PATH = "/media_messaging/media_cache/asyncdb/cache_db.db";
    private static final String CACHE_DIR_PATH = "/media_messaging/media_cache";

    private File mainDb;
    private String baseSkypeFolder;

    protected Connection conn = null;
    protected Connection connStorageDb = null;
    protected Connection connMediaCacheDb = null;

    protected File storageDbPath;
    protected File cacheMediaDbPath;

    private String skypeName;
    private Hashtable<Integer, SkypeConversation> conversations = null;

    List<IItemReader> cachedMediaList = null;

    SkypeAccount account;

    public SkypeSqlite(File file, String mainDbPath) {
        this.mainDb = file;
        this.baseSkypeFolder = new File(mainDbPath).getParent();
        carregaSkypeName();
    }

    @Override
    public void searchMediaCache(IItemSearcher searcher) {
        if (baseSkypeFolder == null)
            return;
        baseSkypeFolder = baseSkypeFolder.replace('\\', '/');
        baseSkypeFolder = searcher.escapeQuery(baseSkypeFolder);

        String query = BasicProps.PATH + ":\"" + baseSkypeFolder + STORAGE_DB_PATH + "\"";
        List<IItemReader> items = searcher.search(query);
        for (IItemReader item : items) {
            if (item.getName().equalsIgnoreCase("storage_db.db")) {
                storageDbPath = getTempFile(item);
                break;
            }
        }
        query = BasicProps.PATH + ":\"" + baseSkypeFolder + CACHE_DB_PATH + "\"~1"; // ~1
                                                                                    // searchers for media_cache_v2,
                                                                                    // media_cache_v3, etc
        items = searcher.search(query);
        for (IItemReader item : items)
            if (item.getName().equalsIgnoreCase("cache_db.db")) {
                cacheMediaDbPath = getTempFile(item);
                break;
            }

        query = BasicProps.PATH + ":\"" + baseSkypeFolder + CACHE_DIR_PATH + "\" -" + BasicProps.TYPE + ":slack";
        cachedMediaList = searcher.search(query);
    }

    private File getTempFile(IItemReader item) {
        try {
            Path temp = Files.createTempFile("sqlite-parser", null);
            IOUtil.copyItemToPath(item, temp);
            return temp.toFile();

        } catch (Exception e) {
            e.printStackTrace();
            return null;
        }
    }

    @Override
    public void close() {
        try {
            if (conn != null)
                conn.close();
            if (connStorageDb != null)
                connStorageDb.close();
            if (connMediaCacheDb != null)
                connMediaCacheDb.close();
            if (storageDbPath != null)
                storageDbPath.delete();
            if (cacheMediaDbPath != null)
                cacheMediaDbPath.delete();

        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public Connection getConnection() throws SkypeParserException {
        if (conn != null) {
            return conn;
        } else {
            try {
                this.conn = DriverManager.getConnection("jdbc:sqlite:" + mainDb.getAbsolutePath());
                return conn;

            } catch (SQLException ex) {
                throw new SkypeParserException(ex);
            }

        }
    }

    public Connection getStorageDbConnection() throws SkypeParserException {
        if (storageDbPath == null) {
            return null;
        }

        if (connStorageDb != null) {
            return connStorageDb;
        } else {
            try {
                this.connStorageDb = DriverManager.getConnection("jdbc:sqlite:" + storageDbPath.getAbsolutePath());
                return connStorageDb;

            } catch (SQLException ex) {
                throw new SkypeParserException(ex);
            }

        }
    }

    public Connection getMediaCacheDbConnection() throws SkypeParserException {
        if (cacheMediaDbPath == null) {
            return null;
        }

        if (connMediaCacheDb != null) {
            return connMediaCacheDb;
        } else {
            try {
                this.connMediaCacheDb = DriverManager
                        .getConnection("jdbc:sqlite:" + cacheMediaDbPath.getAbsolutePath());
                return connMediaCacheDb;

            } catch (SQLException ex) {
                throw new SkypeParserException(ex);
            }

        }
    }

    public static final String SELECT_SKYPENAME = "select skypename, "
            + "id,"
            + "avatar_timestamp*1000 as avatar_timestamp,"
            + "avatar_image,"
            + "mood_timestamp*1000 as mood_timestamp,"
            + "mood_text,"
            + "profile_timestamp*1000 as profile_timestamp,"
            + "about,"
            + "phone_home,"
            + "phone_office,"
            + "emails,"
            + "phone_mobile,"
            + "fullname,"
            + "skypename,"
            + "birthday,"
            + "country,"
            + "province,"
            + "city,"
            + "registration_timestamp*1000 as registration_timestamp"
            + " from accounts";

    public void carregaSkypeName() {

        try (Statement stmt = getConnection().createStatement()) {
            ResultSet rs = stmt.executeQuery(SkypeSqlite.SELECT_SKYPENAME);

            rs.next();

            skypeName = rs.getString("skypename");

            account = new SkypeAccount();
            account.setSkypeName(skypeName);
            account.setId(Short.toString(rs.getShort("id")));
            account.setAbout(rs.getString("about"));
            account.setMood(rs.getString("mood_text"));
            account.setFullname(rs.getString("fullname"));
            account.setPhoneHome(rs.getString("phone_home"));
            account.setPhoneMobile(rs.getString("phone_mobile"));
            account.setPhoneOffice(rs.getString("phone_office"));
            account.setCity(rs.getString("city"));
            account.setProvince(rs.getString("province"));
            account.setCountry(rs.getString("country"));
            int birthday = rs.getInt("birthday");
            if (!rs.wasNull()) {
                int ano = birthday / 10000;
                int mes = (birthday - ano * 10000) / 100;
                int dia = birthday % 100;
                Calendar cal = Calendar.getInstance();
                cal.setTimeInMillis(0);
                cal.set(ano, mes - 1, dia);
                account.setBirthday(cal.getTime());
            }
            byte[] b = rs.getBytes("avatar_image");
            if (b != null) {
                account.setAvatar(getThumb(b));
            } else {
                account.setAvatar(null);
            }
            account.setEmail(rs.getString("emails"));

            if (rs.getDate("profile_timestamp") != null) {
                account.setProfileTimestamp(rs.getDate("profile_timestamp"));
            }
            if (rs.getDate("avatar_timestamp") != null) {
                account.setAvatarTimestamp(rs.getDate("avatar_timestamp"));
            }
            if (rs.getDate("mood_timestamp") != null) {
                account.setMoodTimestamp(rs.getDate("mood_timestamp"));
            }
            if (rs.getDate("registration_timestamp") != null) {
                account.setRegistrationTimestamp(rs.getDate("registration_timestamp"));
            }

        } catch (SQLException e) {
            // TODO Auto-generated catch block
            e.printStackTrace();
        } catch (SkypeParserException e) {
            // TODO Auto-generated catch block
            e.printStackTrace();
        }
    }

    private byte[] getThumb(byte[] bytes) {
        int start = 0, end = bytes.length - 1;
        while (bytes[start] == 0)
            start++;
        while (bytes[end] == 0)
            end--;
        return ArrayUtils.subarray(bytes, start, end + 1);
    }

    private static final String SELECT_CACHE_DB = "select id, key, serialized_data, actual_size from assets where key like '%URI' order by actual_size desc";

    private class NameSize {
        String name;
        long size;
    }

    private NameSize getFileNameFromCacheDb(String uri) {

        if (cacheMediaDbPath == null) {
            return null;
        }

        try (Statement stmt = this.getMediaCacheDbConnection().createStatement()) {

            String select = SELECT_CACHE_DB.replaceAll("URI", uri);
            ResultSet rs = stmt.executeQuery(select);

            if (!rs.next())
                return null;

            byte[] bytes = rs.getBytes("serialized_data");
            String str = new String(bytes, "windows-1252");
            String prefix = "$CACHE/\\\\";
            int start = str.indexOf(prefix) + prefix.length();
            int end = start;
            for (; end < bytes.length - 1; end++)
                if (bytes[end] == 0)
                    break;

            NameSize result = new NameSize();
            result.name = str.substring(start, end - 1);
            result.size = rs.getLong("actual_size");

            return result;

        } catch (Exception e) {
            e.printStackTrace();
        }
        return null;
    }

    public static final String SELECT_URI = "select * from  documents d "
            + " left join contents c ON c.document_id = d.id ";

    public SkypeMessageUrlFile getLocalUri(String uri) {

        /* Se existe o banco de cache */
        if (storageDbPath != null) {
            SkypeMessageUrlFile urlFile = new SkypeMessageUrlFile();
            urlFile.setUri(uri);

            try (Statement stmt = getStorageDbConnection().createStatement()) {

                String select = SkypeSqlite.SELECT_URI + " where d.uri = '" + uri + "'";
                ResultSet rs = stmt.executeQuery(select);

                if (!rs.next()) {
                    return getCacheFileFromCacheDb(urlFile);
                }

                urlFile.setId(rs.getInt("id"));
                urlFile.setLocalFile(rs.getString("local_path"));
                urlFile.setSize(rs.getInt("content_size"));
                try {
                    // may not exist
                    urlFile.setFilename(rs.getString("file_name"));
                } catch (SQLException e) {
                }

                // search thumb
                for (IItemReader item : cachedMediaList) {
                    String nome = item.getName();
                    if (nome.startsWith("i" + urlFile.getId() + "^") && nome.contains("thumb")) {
                        urlFile.setThumbFile(item);
                        break;
                    }
                }

                boolean originalFound = false;
                for (IItemReader item : cachedMediaList) {
                    String nome = item.getName();
                    if (nome.startsWith("i" + urlFile.getId() + "^") && item.getLength() == urlFile.getSize()) {
                                                                                                                 //
                        urlFile.setCacheFile(item);
                        originalFound = true;
                        break;
                    }
                }
                if (!originalFound)
                    return getCacheFileFromCacheDb(urlFile);

                return urlFile;

            } catch (SQLException e) {
                e.printStackTrace();

            } catch (SkypeParserException e) {
                e.printStackTrace();
            }
            return null;
        } else {
            return null;
        }
    }

    private SkypeMessageUrlFile getCacheFileFromCacheDb(SkypeMessageUrlFile urlFile) {
        NameSize nameSize = getFileNameFromCacheDb(urlFile.getUri());
        if (nameSize != null) {
            String name = nameSize.name;
            if (name.startsWith("^") && name.indexOf("^", 1) == 51) {
                name = name.split("\\^")[1];
            }
            for (IItemReader item : cachedMediaList) {
                if (item.getName().contains(name) && item.getLength() == nameSize.size) {
                    urlFile.setCacheFile(item);
                    return urlFile;
                }
            }
        }
        return null;
    }

    public static final String SELECT_MESSAGES = " select c.id as convo_id, "
            + " c.identity,"
            + "    c.displayname,"
            + "    c.last_activity_timestamp*1000 as last_activity_timestamp,"
            + "    c.creation_timestamp*1000 as creation_timestamp,"
            + "   m.id as messageId,"
            + "   m.author,"
            + "    m.from_dispname,"
            + "    m.dialog_partner,"
            + "    m.timestamp*1000 as timestamp,"
            + "    m.body_xml,"
            + "    m.chatmsg_type,"
            + "    m.sending_status,"
            + "    m.type,"
            + "    m.edited_by,"
            + "    m.edited_timestamp*1000 as edited_timestamp,"
            + "    m.reason,"
            + "	   m.chatmsg_status, "
            + "    m.remote_id, "
            + "    chats.participants, "
            + "    chats.activemembers, "
            + "    chats.type as chattype,"
            + "	   chats.name as chatname,"
            + "    c.identity,"
            + "    c.displayname "
            + "    from conversations c LEFT JOIN Messages m "
            + "            ON c.id = m.convo_id and m.type in (61,63,201,68,50,51) "
            + "            LEFT JOIN chats ON chats.name = m.chatname "
            + " order by c.id, m.timestamp*1000 ";

    public static final String SELECT_PARTICIPANTS = " select p.identity from Participants p"
            + " where p.convo_id = ? "
            + " and p.identity <> ( select skypename from Accounts )";

    private SkypeConversation criaConvResultSet(ResultSet rs) throws SkypeParserException {
        /* Prepara consulta dos participantes de conversas - usado adiante no método */
        try (PreparedStatement partsstmt = getConnection().prepareStatement(SELECT_PARTICIPANTS)) {
            SkypeConversation c = new SkypeConversation();

            c.setChatName(rs.getString("chatname"));
            c.setDisplayName(rs.getString("displayname"));
            c.setCreationDate(rs.getDate("creation_timestamp"));
            c.setLastActivity(rs.getDate("last_activity_timestamp"));
            c.setId(rs.getString("convo_id"));

            /* busca e preenche os participantes da conversa */
            partsstmt.setInt(1, Integer.parseInt(c.getId()));
            ResultSet parts = partsstmt.executeQuery();
            ArrayList<String> participantes = new ArrayList<String>();
            while (parts.next()) {
                participantes.add(parts.getString("identity"));
            }
            c.setParticipantes(participantes);

            return c;
        } catch (SQLException e) {
            throw new SkypeParserException(e);
        }
    }

    @Override
    public List<SkypeConversation> extraiMensagens() throws SkypeParserException {
        conversations = new Hashtable<Integer, SkypeConversation>();

        try (Statement stmt = getConnection().createStatement();) {
            ResultSet rs = stmt.executeQuery(SkypeSqlite.SELECT_MESSAGES);

            List<SkypeConversation> resultado = new ArrayList<SkypeConversation>();

            SkypeConversation c = null;
            List<SkypeMessage> mensagens = new ArrayList<SkypeMessage>();

            while (rs.next()) {
                /* caso seja o primeiro registro sendo processado */
                if (c == null) {
                    c = criaConvResultSet(rs);
                    resultado.add(c);
                    conversations.put(Integer.parseInt(c.getId()), c);
                }

                /*
                 * se a mensagem for de uma conversa diferente da mensagem imediatamente
                 * anterior
                 */
                if (!rs.getString("convo_id").contentEquals(c.getId())) {
                    /* atribui a lista de mensagens à conversação anterior e limpa a lista */
                    c.setMessages(mensagens);
                    mensagens = new ArrayList<SkypeMessage>();

                    /* cria uma nova conversação */
                    c = criaConvResultSet(rs);
                    resultado.add(c);
                    conversations.put(Integer.parseInt(c.getId()), c);
                }

                SkypeMessage sm = null;

                if (!rs.wasNull()) {
                    int messageType = rs.getInt("type");

                    sm = new SkypeMessage();
                    sm.setId(Long.toString(rs.getLong("messageId")));
                    sm.setAutor(rs.getString("author"));
                    sm.setFromMe(skypeName.equals(sm.getAutor()));
                    if ((sm.getAutor() != null) && !sm.getAutor().equals(skypeName)) {
                        sm.setDestino(skypeName);
                    } else {
                        sm.setDestino(rs.getString("identity"));
                    }
                    sm.setConteudo(rs.getString("body_xml"));
                    sm.setData(rs.getDate("timestamp"));
                    sm.setEditor(rs.getString("edited_by"));
                    if (rs.getDate("edited_timestamp") != null) {
                        sm.setDataEdicao(rs.getDate("edited_timestamp"));
                    }
                    sm.setTipo(rs.getInt("type"));
                    sm.setChatMessageStatus(rs.getInt("chatmsg_status"));
                    sm.setSendingStatus(rs.getInt("sending_status"));
                    sm.setIdRemoto(rs.getInt("remote_id"));
                    sm.setConversation(c);

                    if (messageType == 201) {
                        String prefix = "uri=\"";
                        int idx = sm.getConteudo().indexOf(prefix);
                        if (idx != -1) {
                            idx += prefix.length();
                            int end = sm.getConteudo().indexOf("\"", idx + 1);
                            if (end != -1) {
                                String uri = sm.getConteudo().substring(idx, end);
                                sm.setAnexoUri(getLocalUri(uri));
                            }
                        }
                    }
                }

                if (sm != null) {
                    mensagens.add(sm);
                }
            }

            /* atribui a última lista de mensagens à conversação */
            if (c != null)
                c.setMessages(mensagens);

            return resultado;

        } catch (SQLException ex) {
            throw new SkypeParserException(ex);
        }
    }

    public static final String SELECT_CONTACTS = "SELECT id, fullname, skypename, city, displayname, assigned_phone1, assigned_phone2, assigned_phone3,"
            + " pstnnumber, about, avatar_image, birthday, emails, "
            + " profile_timestamp*1000 as profile_timestamp,"
            + " avatar_timestamp*1000 as avatar_timestamp,"
            + " lastonline_timestamp*1000 as lastonline_timestamp,"
            + " lastused_timestamp*1000 as lastused_timestamp "
            + "from contacts";

    @Override
    public List<SkypeContact> extraiContatos() throws SkypeParserException {
        try (Statement stmt = getConnection().createStatement();) {

            ResultSet rs = stmt.executeQuery(SkypeSqlite.SELECT_CONTACTS);

            List<SkypeContact> resultado = new ArrayList<SkypeContact>();

            while (rs.next()) {
                SkypeContact c = new SkypeContact();

                c.setId(rs.getString("id"));
                c.setFullName(rs.getString("fullname"));
                c.setSkypeName(rs.getString("skypename"));
                c.setCity(rs.getString("city"));
                c.setDisplayName(rs.getString("displayname"));

                String phones = rs.getString("assigned_phone1");
                if (phones == null)
                    phones = "";
                if (rs.getString("assigned_phone2") != null) {
                    if (!phones.isEmpty())
                        phones += " / ";
                    phones += rs.getString("assigned_phone2");
                }
                if (rs.getString("assigned_phone3") != null) {
                    if (!phones.isEmpty())
                        phones += " / ";
                    phones += rs.getString("assigned_phone3");
                }
                c.setAssignedPhone(phones);

                c.setPstnNumber(rs.getString("pstnnumber"));
                c.setAbout(rs.getString("about"));
                byte[] b = rs.getBytes("avatar_image");
                if (b != null) {
                    c.setAvatar(getThumb(b));
                } else {
                    c.setAvatar(null);
                }
                int birthday = rs.getInt("birthday");
                if (!rs.wasNull()) {
                    int ano = birthday / 10000;
                    int mes = (birthday - ano * 10000) / 100;
                    int dia = birthday - ano * 10000 - mes * 100;
                    Calendar cal = Calendar.getInstance();
                    cal.setTimeInMillis(0);
                    cal.set(ano, mes - 1, dia);
                    c.setBirthday(cal.getTime());
                }

                c.setEmail(rs.getString("emails"));

                if (rs.getDate("profile_timestamp") != null) {
                    c.setProfileDate(rs.getDate("profile_timestamp"));
                }
                if (rs.getDate("avatar_timestamp") != null) {
                    c.setAvatarDate(rs.getDate("avatar_timestamp"));
                }
                if (rs.getDate("lastused_timestamp") != null) {
                    c.setLastUsed(rs.getDate("lastused_timestamp"));
                }
                if (rs.getDate("lastonline_timestamp") != null) {
                    c.setLastOnlineDate(rs.getDate("lastonline_timestamp"));
                }

                // c.setAvatar(ArrayUtils.subarray(rs.getBytes("avatar_image"), 1,
                // rs.getBytes("avatar_image").length-1));

                resultado.add(c);
            }

            return resultado;

        } catch (SQLException ex) {
            throw new SkypeParserException(ex);
        }
    }

    public static final String SELECT_FILE_TRANSFER = "select  "
            + "     t.id as id,"
            + "     t.convo_id as convo_id,"
            + "		t.type as type,"
            + "		t.starttime*1000 as starttime,"
            + "		t.accepttime*1000 as accepttime,"
            + "		t.finishtime*1000 as finishtime,"
            + "		t.partner_handle as partner_handle,"
            + "		t.filepath as filepath,"
            + "		t.filename as filename,"
            + "		t.filesize as filesize,"
            + "		t.bytestransferred as bytestransferred,"
            + "		t.status as status,"
            + "		m.author as author,"
            + "		m.sending_status,"
            + "		c.identity as identity,"
            + "		t2.partner_handle as partner_origem"
            + "	from Transfers t "
            + "					left join Transfers t2 on t.chatmsg_guid = t2.chatmsg_guid and t.chatmsg_index = t2.chatmsg_index and t2.partner_handle = (select skypename from Accounts)"
            + "					left join Conversations c on c.id = t.convo_id "
            + " 				left join Messages m on m.guid = t.chatmsg_guid ";

    @Override
    public List<SkypeFileTransfer> extraiTransferencias() throws SkypeParserException {
        try (Statement stmt = getConnection().createStatement();) {

            ResultSet rs = stmt.executeQuery(SkypeSqlite.SELECT_FILE_TRANSFER);

            List<SkypeFileTransfer> resultado = new ArrayList<SkypeFileTransfer>();

            if (conversations == null) {
                extraiMensagens();
            }

            while (rs.next()) {
                SkypeFileTransfer f = new SkypeFileTransfer();

                f.setId(rs.getInt("id"));
                f.setConversation(conversations.get(rs.getInt("convo_id")));
                f.setAccept(rs.getDate("accepttime"));
                f.setType(rs.getShort("type"));
                f.setStart(rs.getDate("starttime"));
                f.setFinish(rs.getDate("finishtime"));
                f.setFilePath(rs.getString("filepath"));
                f.setFilename(rs.getString("filename"));
                f.setBytesTransferred(rs.getInt("bytestransferred"));
                f.setFileSize(rs.getInt("filesize"));
                f.setStatus(rs.getShort("status"));

                f.setFrom(rs.getString("author"));// considera a origem da transferência o autor da
                                                  // mensagem
                if (rs.wasNull()) {
                    // se o autor foi nulo
                    f.setFrom(rs.getString("partner_origem")); // considera a origem o partner_handle de
                                                               // um registro com a mesma chatmsg_guid + chatmsg_index e
                                                               // com mesmo skypename
                    if (rs.wasNull()) {
                        // se ainda nulo, considera a origem o próprio partner_handle da transferência
                        f.setFrom(rs.getString("partner_handle"));
                    } else {
                        // se não for nulo e o partner_handle for igual à conta, indica um registro de
                        // oferta de arquivo
                        if (f.getFrom().equals(rs.getString("partner_handle"))) {
                            f.setType((short) 3); // oferta de arquivo
                        }
                    }
                }
                if (!skypeName.equals(f.getFrom())) {
                    f.setTo(skypeName); // se o autor não for o proprio usuário considera-o como destino da troca de
                                        // arquivo
                } else {
                    if (f.getType() == 2) {
                        f.setTo(rs.getString("partner_handle"));
                    } else {
                        f.setTo(rs.getString("identity"));
                    }
                }

                resultado.add(f);
            }

            return resultado;

        } catch (SQLException ex) {
            throw new SkypeParserException(ex);
        }
    }

    @Override
    public String getSkypeName() {
        return skypeName;
    }

    @Override
    public SkypeAccount getAccount() {
        return account;
    }

}
