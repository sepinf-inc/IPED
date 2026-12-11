package iped.parsers.browsers.firefox;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.apache.tika.exception.TikaException;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.extractor.ParsingEmbeddedDocumentExtractor;
import org.apache.tika.io.TemporaryResources;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.ToXMLContentHandler;
import org.apache.tika.sax.XHTMLContentHandler;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import com.fasterxml.jackson.core.JsonParseException;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.github.openjson.JSONObject;

import iped.parsers.browsers.AbstractSqliteBrowserParser;
import iped.parsers.browsers.Download;
import iped.parsers.browsers.ResumedVisit;
import iped.parsers.browsers.Visit;
import iped.parsers.sqlite.SQLite3Parser;
import iped.parsers.standard.StandardParser;
import iped.properties.BasicProps;
import iped.properties.ExtraProperties;
import iped.utils.EmptyInputStream;

/**
 * Parser para histórico do Firefox
 *
 * https://developer.mozilla.org/en-US/docs/Mozilla/Tech/Places/Database
 * https://forensicswiki.org/wiki/Mozilla_Firefox
 * 
 * @author Paulo César Herrmann Wanner <herrmann.pchw@pf.gov.br>
 */
public class FirefoxSqliteParser extends AbstractSqliteBrowserParser {

    /**
     * 
     */
    private static final long serialVersionUID = 1L;

    public static final MediaType MOZ_PLACES = MediaType.application("x-firefox-places");

    public static final MediaType MOZ_HISTORY = MediaType.application("x-firefox-history");

    public static final MediaType MOZ_HISTORY_REG = MediaType.application("x-firefox-history-registry");

    public static final MediaType MOZ_BOOKMARKS = MediaType.application("x-firefox-bookmarks");

    public static final MediaType MOZ_BOOKMARKS_REG = MediaType.application("x-firefox-bookmarks-registry");

    public static final MediaType MOZ_DOWNLOADS = MediaType.application("x-firefox-downloads");

    public static final MediaType MOZ_DOWNLOADS_REG = MediaType.application("x-firefox-downloads-registry");

    private static Set<MediaType> SUPPORTED_TYPES = MediaType.set(MOZ_PLACES);

    private SQLite3Parser sqliteParser = new SQLite3Parser();

    @Override
    public Set<MediaType> getSupportedTypes(ParseContext context) {
        return SUPPORTED_TYPES;
    }

    @Override
    public void parse(InputStream stream, ContentHandler handler, Metadata metadata, ParseContext context)
            throws IOException, SAXException, TikaException {

        TemporaryResources tmp = new TemporaryResources();
        File bookmarksFile = tmp.createTemporaryFile();
        File historyFile = tmp.createTemporaryFile();
        File downloadFile = tmp.createTemporaryFile();
        TikaInputStream tis = TikaInputStream.get(stream, tmp);

        try (Connection connection = getConnection(tis, metadata, context)) {

            EmbeddedDocumentExtractor extractor = context.get(EmbeddedDocumentExtractor.class,
                    new ParsingEmbeddedDocumentExtractor(context));

            List<ResumedVisit> resumedHistory = getResumedHistory(connection, metadata, context);
            List<Visit> history = getHistory(connection, metadata, context);
            List<FirefoxMozBookmark> bookmarks = getBookmarks(connection, metadata, context);
            List<Download> downloads = getDownloads(connection, metadata, context);

            if (extractor.shouldParseEmbedded(metadata)) {

                /* BOOKMARK */
                try (FileOutputStream tmpBookmarksFile = new FileOutputStream(bookmarksFile)) {

                    ToXMLContentHandler bookmarksHandler = new ToXMLContentHandler(tmpBookmarksFile, "UTF-8");
                    Metadata bookmarksMetadata = new Metadata();
                    bookmarksMetadata.add(StandardParser.INDEXER_CONTENT_TYPE, MOZ_BOOKMARKS.toString());
                    bookmarksMetadata.add(TikaCoreProperties.RESOURCE_NAME_KEY, "Firefox Bookmarks");
                    bookmarksMetadata.add(ExtraProperties.ITEM_VIRTUAL_ID, String.valueOf(0));
                    bookmarksMetadata.set(BasicProps.HASCHILD, "true");
                    bookmarksMetadata.set(ExtraProperties.DECODED_DATA, Boolean.TRUE.toString());

                    parseFirefoxBookmarks(bookmarksHandler, bookmarksMetadata, context, bookmarks);

                    try (FileInputStream fis = new FileInputStream(bookmarksFile)) {
                        extractor.parseEmbedded(fis, handler, bookmarksMetadata, true);
                    }
                }

                int i = 0;
                for (FirefoxMozBookmark b : bookmarks) {

                    if (!extractEntries)
                        break;

                    i++;
                    Metadata metadataBookmark = new Metadata();

                    metadataBookmark.add(StandardParser.INDEXER_CONTENT_TYPE, MOZ_BOOKMARKS_REG.toString());
                    metadataBookmark.add(TikaCoreProperties.RESOURCE_NAME_KEY, "Firefox Bookmark Entry " + i);
                    metadataBookmark.add(TikaCoreProperties.TITLE, b.getTitle());
                    metadataBookmark.set(TikaCoreProperties.CREATED, b.getDateAdded());
                    metadataBookmark.set(TikaCoreProperties.MODIFIED, b.getLastModified());
                    metadataBookmark.add(ExtraProperties.URL, b.getUrl());
                    metadataBookmark.add(ExtraProperties.PARENT_VIRTUAL_ID, String.valueOf(0));
                    metadataBookmark.add((BasicProps.LENGTH), "");
                    metadataBookmark.set(ExtraProperties.DECODED_DATA, Boolean.TRUE.toString());

                    extractor.parseEmbedded(new EmptyInputStream(), handler, metadataBookmark, true);
                }

                /* HISTORY */
                try (FileOutputStream tmpHistoryFile = new FileOutputStream(historyFile)) {

                    ToXMLContentHandler historyHandler = new ToXMLContentHandler(tmpHistoryFile, "UTF-8");
                    Metadata historyMetadata = new Metadata();
                    historyMetadata.add(StandardParser.INDEXER_CONTENT_TYPE, MOZ_HISTORY.toString());
                    historyMetadata.add(TikaCoreProperties.RESOURCE_NAME_KEY, "Firefox History");
                    historyMetadata.add(ExtraProperties.ITEM_VIRTUAL_ID, String.valueOf(1));
                    historyMetadata.set(BasicProps.HASCHILD, "true");
                    historyMetadata.set(ExtraProperties.DECODED_DATA, Boolean.TRUE.toString());

                    parseFirefoxResumedHistory(historyHandler, historyMetadata, context, resumedHistory);

                    try (FileInputStream fis = new FileInputStream(historyFile)) {
                        extractor.parseEmbedded(fis, handler, historyMetadata, true);
                    }
                }

                i = 0;
                for (Visit h : history) {

                    if (!extractEntries)
                        break;

                    i++;
                    Metadata metadataHistory = new Metadata();

                    metadataHistory.add(StandardParser.INDEXER_CONTENT_TYPE, MOZ_HISTORY_REG.toString());
                    metadataHistory.add(TikaCoreProperties.RESOURCE_NAME_KEY, "Firefox History Entry " + i);
                    metadataHistory.add(TikaCoreProperties.TITLE, h.getTitle());
                    metadataHistory.set(ExtraProperties.ACCESSED, h.getVisitDate());
                    metadataHistory.set(ExtraProperties.VISIT_DATE, h.getVisitDate());
                    metadataHistory.add(ExtraProperties.URL, h.getUrl());
                    metadataHistory.add(ExtraProperties.PARENT_VIRTUAL_ID, String.valueOf(1));
                    metadataHistory.add((BasicProps.LENGTH), "");
                    metadataHistory.set(ExtraProperties.DECODED_DATA, Boolean.TRUE.toString());

                    extractor.parseEmbedded(new EmptyInputStream(), handler, metadataHistory, true);
                }

                /* DOWNLOAD */
                try (FileOutputStream tmpDownloadFile = new FileOutputStream(downloadFile)) {

                    ToXMLContentHandler downloadsHandler = new ToXMLContentHandler(tmpDownloadFile, "UTF-8");
                    Metadata downloadsMetadata = new Metadata();
                    downloadsMetadata.add(StandardParser.INDEXER_CONTENT_TYPE, MOZ_DOWNLOADS.toString());
                    downloadsMetadata.add(TikaCoreProperties.RESOURCE_NAME_KEY, "Firefox Downloads");
                    downloadsMetadata.add(ExtraProperties.ITEM_VIRTUAL_ID, String.valueOf(2));
                    downloadsMetadata.set(BasicProps.HASCHILD, "true");
                    downloadsMetadata.set(ExtraProperties.DECODED_DATA, Boolean.TRUE.toString());

                    parseFirefoxDownloads(downloadsHandler, downloadsMetadata, context, downloads);

                    try (FileInputStream fis = new FileInputStream(downloadFile)) {
                        extractor.parseEmbedded(fis, handler, downloadsMetadata, true);
                    }
                }

                i = 0;
                for (Download d : downloads) {

                    if (!extractEntries)
                        break;

                    i++;
                    Metadata metadataDownload = new Metadata();

                    metadataDownload.add(StandardParser.INDEXER_CONTENT_TYPE, MOZ_DOWNLOADS_REG.toString());
                    metadataDownload.add(TikaCoreProperties.RESOURCE_NAME_KEY, "Firefox Download Entry " + i);
                    metadataDownload.add(ExtraProperties.URL, d.getUrlFromDownload());
                    metadataDownload.add(ExtraProperties.LOCAL_PATH, d.getDownloadedLocalPath());
                    metadataDownload.set(TikaCoreProperties.CREATED, d.getDownloadedDate());
                    metadataDownload.set(ExtraProperties.DOWNLOAD_DATE, d.getDownloadedDate());
                    if (d.getTotalBytes() != null)
                        metadataDownload.add(ExtraProperties.DOWNLOAD_TOTAL_BYTES, d.getTotalBytes().toString());
                    if (d.getReceivedBytes() != null)
                        metadataDownload.add(ExtraProperties.DOWNLOAD_RECEIVED_BYTES, d.getReceivedBytes().toString());
                    metadataDownload.add(ExtraProperties.PARENT_VIRTUAL_ID, String.valueOf(2));
                    metadataDownload.add((BasicProps.LENGTH), "");
                    metadataDownload.set(ExtraProperties.DECODED_DATA, Boolean.TRUE.toString());

                    extractor.parseEmbedded(new EmptyInputStream(), handler, metadataDownload, true);
                }
            }

        } catch (Exception e) {
            sqliteParser.parse(tis, handler, metadata, context);
            throw new TikaException("SQLite parsing exception", e);

        } finally {
            tmp.close();
        }
    }

    private void parseFirefoxBookmarks(ContentHandler handler, Metadata metadata, ParseContext context,
            List<FirefoxMozBookmark> bookmarks) throws IOException, SAXException, TikaException {

        XHTMLContentHandler xHandler = null;

        try {

            xHandler = new XHTMLContentHandler(handler, metadata);
            xHandler.startDocument();

            xHandler.startElement("head");
            xHandler.startElement("style");
            xHandler.characters("table {border-collapse: collapse;} table, td, th {border: 1px solid black;}");
            xHandler.endElement("style");
            xHandler.endElement("head");

            xHandler.startElement("h2 align=center");
            xHandler.characters("Mozilla Firefox Bookmarked Sites");
            xHandler.endElement("h2");
            xHandler.startElement("br");
            xHandler.startElement("br");

            xHandler.startElement("table");

            xHandler.startElement("tr");

            xHandler.startElement("th");
            xHandler.characters("");
            xHandler.endElement("th");

            xHandler.startElement("th");
            xHandler.characters("TITLE");
            xHandler.endElement("th");

            xHandler.startElement("th");
            xHandler.characters("ADDED DATE (UTC)");
            xHandler.endElement("th");

            xHandler.startElement("th");
            xHandler.characters("LAST MODIFIED DATE (UTC)");
            xHandler.endElement("th");

            xHandler.startElement("th");
            xHandler.characters("URL");
            xHandler.endElement("th");

            xHandler.endElement("tr");

            int i = 1;

            for (FirefoxMozBookmark b : bookmarks) {
                xHandler.startElement("tr");

                xHandler.startElement("td");
                xHandler.characters(Integer.toString(i));
                xHandler.endElement("td");

                xHandler.startElement("td");
                xHandler.characters(b.getTitle());
                xHandler.endElement("td");

                xHandler.startElement("td");
                xHandler.characters(b.getDateAddedAsString());
                xHandler.endElement("td");

                xHandler.startElement("td");
                xHandler.characters(b.getLastModifiedAsString());
                xHandler.endElement("td");

                xHandler.startElement("td");
                xHandler.characters(b.getUrl());
                xHandler.endElement("td");

                xHandler.endElement("tr");

                i++;
            }

            xHandler.endElement("table");

            xHandler.endDocument();

        } finally {
            if (xHandler != null)
                xHandler.endDocument();
        }

    }

    private void parseFirefoxDownloads(ContentHandler handler, Metadata metadata, ParseContext context,
            List<Download> downloads) throws IOException, SAXException, TikaException {

        XHTMLContentHandler xHandler = null;

        try {

            xHandler = new XHTMLContentHandler(handler, metadata);
            xHandler.startDocument();

            xHandler.startElement("head");
            xHandler.startElement("style");
            xHandler.characters("table {border-collapse: collapse;} table, td, th {border: 1px solid black;}");
            xHandler.endElement("style");
            xHandler.endElement("head");

            xHandler.startElement("h2 align=center");
            xHandler.characters("Mozilla Firefox Downloads");
            xHandler.endElement("h2");
            xHandler.startElement("br");
            xHandler.startElement("br");

            xHandler.startElement("table");

            xHandler.startElement("tr");

            xHandler.startElement("th");
            xHandler.characters("");
            xHandler.endElement("th");

            xHandler.startElement("th");
            xHandler.characters("DOWNLOAD DATE (UTC)");
            xHandler.endElement("th");

            xHandler.startElement("th");
            xHandler.characters("PATH");
            xHandler.endElement("th");

            xHandler.startElement("th");
            xHandler.characters("TOTAL BYTES");
            xHandler.endElement("th");

            xHandler.startElement("th");
            xHandler.characters("URL");
            xHandler.endElement("th");

            xHandler.endElement("tr");

            int i = 1;

            for (Download d : downloads) {
                xHandler.startElement("tr");

                xHandler.startElement("td");
                xHandler.characters(Integer.toString(i));
                xHandler.endElement("td");

                xHandler.startElement("td");
                xHandler.characters(d.getDownloadedDateAsString());
                xHandler.endElement("td");

                xHandler.startElement("td");
                xHandler.characters(d.getDownloadedLocalPath());
                xHandler.endElement("td");

                Long size = d.getTotalBytes();
                xHandler.startElement("td");
                xHandler.characters(size != null ? size.toString() : "-");
                xHandler.endElement("td");

                xHandler.startElement("td");
                xHandler.characters(d.getUrlFromDownload());
                xHandler.endElement("td");

                xHandler.endElement("tr");

                i++;
            }

            xHandler.endElement("table");

            xHandler.endDocument();

        } finally {
            if (xHandler != null)
                xHandler.endDocument();
        }
    }

    private void parseFirefoxResumedHistory(ContentHandler handler, Metadata metadata, ParseContext context,
            List<ResumedVisit> resumedHistory) throws IOException, SAXException, TikaException {

        XHTMLContentHandler xHandler = null;

        try {

            xHandler = new XHTMLContentHandler(handler, metadata);
            xHandler.startDocument();

            xHandler.startElement("head");
            xHandler.startElement("style");
            xHandler.characters("table {border-collapse: collapse;} table, td, th {border: 1px solid black;}");
            xHandler.endElement("style");
            xHandler.endElement("head");

            xHandler.startElement("h2 align=center");
            xHandler.characters("Mozilla Firefox Visited Sites Resumed History");
            xHandler.endElement("h2");
            xHandler.startElement("br");
            xHandler.startElement("br");

            xHandler.startElement("table");

            xHandler.startElement("tr");

            xHandler.startElement("th");
            xHandler.characters("");
            xHandler.endElement("th");

            xHandler.startElement("th");
            xHandler.characters("TITLE");
            xHandler.endElement("th");

            xHandler.startElement("th");
            xHandler.characters("VISIT COUNT");
            xHandler.endElement("th");

            xHandler.startElement("th");
            xHandler.characters("LAST VISIT DATE (UTC)");
            xHandler.endElement("th");

            xHandler.startElement("th");
            xHandler.characters("URL");
            xHandler.endElement("th");

            xHandler.endElement("tr");

            int i = 1;

            for (ResumedVisit h : resumedHistory) {

                xHandler.startElement("tr");

                xHandler.startElement("td");
                xHandler.characters(Integer.toString(i));
                xHandler.endElement("td");

                xHandler.startElement("td");
                xHandler.characters(h.getTitle());
                xHandler.endElement("td");

                xHandler.startElement("td");
                xHandler.characters(Long.toString(h.getVisitCount()));
                xHandler.endElement("td");

                xHandler.startElement("td");
                xHandler.characters(h.getLastVisitDateAsString());
                xHandler.endElement("td");

                xHandler.startElement("td");
                xHandler.characters(h.getUrl());
                xHandler.endElement("td");

                xHandler.endElement("tr");

                i++;
            }

            xHandler.endElement("table");

            xHandler.endDocument();

        } finally {
            if (xHandler != null)
                xHandler.endDocument();
        }
    }

    protected List<ResumedVisit> getResumedHistory(Connection connection, Metadata metadata, ParseContext context)
            throws SQLException {
        List<ResumedVisit> resumedHistory = new ArrayList<ResumedVisit>();

        Statement st = null;
        try {
            st = connection.createStatement();
            // moz_places save date as Unix epoch time in microseconds
            // java Date use epoch time in milliseconds
            String sql = "SELECT moz_places.id, moz_places.title, moz_places.url, visit_count, latest/1000 "
                    + "FROM moz_places "
                    + "INNER JOIN (SELECT place_id, MAX(visit_date) AS latest FROM moz_historyvisits GROUP BY place_id) "
                    + "ON moz_places.id = place_id ORDER BY moz_places.visit_count DESC;";
            ResultSet rs = st.executeQuery(sql);

            while (rs.next()) {
                resumedHistory.add(new ResumedVisit(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getLong(4),
                        rs.getLong(5)));
            }
        } finally {
            if (st != null)
                st.close();
        }
        return resumedHistory;

    }

    protected List<Visit> getHistory(Connection connection, Metadata metadata, ParseContext context)
            throws SQLException {
        List<Visit> history = new ArrayList<Visit>();

        Statement st = null;
        try {
            st = connection.createStatement();
            // moz_places save date as Unix epoch time in microseconds
            // java Date use epoch time in milliseconds
            String sql = "SELECT moz_places.id, moz_places.title, moz_historyvisits.visit_date/1000, moz_places.url "
                    + "FROM moz_places, moz_historyvisits "
                    + "WHERE moz_places.id = moz_historyvisits.place_id ORDER BY moz_historyvisits.visit_date;";
            ResultSet rs = st.executeQuery(sql);

            while (rs.next()) {
                history.add(new Visit(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getString(4)));
            }
        } finally {
            if (st != null)
                st.close();
        }
        return history;
    }

    protected List<FirefoxMozBookmark> getBookmarks(Connection connection, Metadata metadata, ParseContext context)
            throws SQLException {
        List<FirefoxMozBookmark> bookmarks = new ArrayList<FirefoxMozBookmark>();

        Statement st = null;
        try {
            st = connection.createStatement();
            // moz_places save date as Unix epoch time in microseconds
            // java Date use epoch time in milliseconds
            String sql = "SELECT moz_bookmarks.id, moz_bookmarks.title, moz_places.url, moz_bookmarks.dateAdded/1000, moz_bookmarks.lastModified/1000 "
                    + "FROM moz_places, moz_bookmarks "
                    + "WHERE moz_places.id = moz_bookmarks.fk ORDER BY moz_bookmarks.dateAdded;";
            ResultSet rs = st.executeQuery(sql);

            while (rs.next()) {
                bookmarks.add(new FirefoxMozBookmark(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getLong(4),
                        rs.getLong(5)));
            }
        } finally {
            if (st != null)
                st.close();
        }
        return bookmarks;
    }

    private List<Download> getDownloads(Connection connection, Metadata metadata, ParseContext context)
            throws SQLException, JsonParseException, JsonMappingException, IOException {
        List<Download> downloads = new ArrayList<Download>();

        Statement st = null;
        try {
            st = connection.createStatement();
            // moz_annos save date as Unix epoch time in milliseconds
            // java Date use epoch time in milliseconds
            // moz_annos save information from downloaded files
            String sql = "SELECT moz_places.id, moz_places.url, path.content, attributes.content "
                    + "FROM moz_places "
                    + "INNER JOIN moz_annos AS path "
                    + "ON (moz_places.id = path.place_id AND path.anno_attribute_id = 3) "
                    + "INNER JOIN moz_annos AS attributes "
                    + "ON (moz_places.id = attributes.place_id AND attributes.anno_attribute_id = 4) ";
            ResultSet rs = st.executeQuery(sql);

            while (rs.next()) {
                // 1- id, 2- date, 3- url, 4- path
                Long id = rs.getLong(1);
                String url = rs.getString(2);
                String path = rs.getString(3);
                String att = rs.getString(4);
                JSONObject json = new JSONObject(att);
                long date = json.getLong("endTime");
                long size = json.getLong("fileSize");
                downloads.add(new Download(id.toString(), date, url, path, size));
            }
        } finally {
            if (st != null)
                st.close();
        }
        return downloads;
    }

//    public static void main(String[] args) {
//
//        try {
//            String filepath = "/tmp/places.sqlite";
//            InputStream input = new FileInputStream(filepath);
//            FirefoxSqliteParser parser = new FirefoxSqliteParser();
//            ParseContext context = new ParseContext();
//            ToXMLContentHandler handler = new ToXMLContentHandler(new FileOutputStream("/tmp/saida.html"), "UTF-8");
//            Metadata metadata = new Metadata();
//            metadata.add(StandardParser.INDEXER_CONTENT_TYPE,
//                    MediaType.application("x-firefox-places").toString());
//            context.set(Parser.class, parser);
//
//            parser.parse(input, handler, metadata, context);
//
//        } catch (Exception e1) {
//            e1.printStackTrace();
//        }
//
//    }

}