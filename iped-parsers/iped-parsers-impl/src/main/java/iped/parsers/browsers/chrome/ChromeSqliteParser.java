package iped.parsers.browsers.chrome;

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

import iped.parsers.browsers.AbstractSqliteBrowserParser;
import iped.parsers.browsers.Download;
import iped.parsers.browsers.ResumedVisit;
import iped.parsers.browsers.Search;
import iped.parsers.browsers.Visit;
import iped.parsers.sqlite.SQLite3Parser;
import iped.parsers.standard.StandardParser;
import iped.properties.BasicProps;
import iped.properties.ExtraProperties;
import iped.utils.EmptyInputStream;

/**
 * Parser para histórico do Chrome
 *
 * https://www.forensicswiki.org/wiki/Google_Chrome
 * https://www.acquireforensics.com/blog/google-chrome-browser-forensics.html
 * http://paper.ijcsns.org/07_book/201609/20160919.pdf
 * 
 * @author Paulo César Herrmann Wanner <herrmann.pchw@pf.gov.br>
 */
public class ChromeSqliteParser extends AbstractSqliteBrowserParser {

    // Visited sites
    // SELECT datetime(((visits.visit_time/1000000)-11644473600), "unixepoch"),
    // urls.url, urls.title FROM urls, visits WHERE urls.id = visits.url;

    // Downloaded files overview
    // SELECT datetime(((downloads.start_time/1000000)-11644473600), "unixepoch"),
    // downloads.tab_url, downloads.current_path, downloads.received_bytes,
    // downloads.total_bytes FROM downloads;
    // SELECT datetime(((downloads.start_time/1000000)-11644473600), "unixepoch"),
    // downloads.target_path, downloads_url_chains.url, downloads.received_bytes,
    // downloads.total_bytes FROM downloads, downloads_url_chains WHERE downloads.id
    // = downloads_url_chains.id;

    /**
     * 
     */
    private static final long serialVersionUID = 1L;

    public static final MediaType CHROME_SQLITE = MediaType.application("x-chrome-sqlite");

    public static final MediaType CHROME_HISTORY = MediaType.application("x-chrome-history");

    public static final MediaType CHROME_HISTORY_REG = MediaType.application("x-chrome-history-registry");

    public static final MediaType CHROME_DOWNLOADS = MediaType.application("x-chrome-downloads");

    public static final MediaType CHROME_DOWNLOADS_REG = MediaType.application("x-chrome-downloads-registry");

    public static final MediaType CHROME_SEARCHES = MediaType.application("x-chrome-searches");

    private static Set<MediaType> SUPPORTED_TYPES = MediaType.set(CHROME_SQLITE);

    private SQLite3Parser sqliteParser = new SQLite3Parser();

    @Override
    public Set<MediaType> getSupportedTypes(ParseContext context) {
        return SUPPORTED_TYPES;
    }

    @Override
    public void parse(InputStream stream, ContentHandler handler, Metadata metadata, ParseContext context)
            throws IOException, SAXException, TikaException {

        TemporaryResources tmp = new TemporaryResources();
        TikaInputStream tis = TikaInputStream.get(stream, tmp);
        File downloadsFile = tmp.createTemporaryFile();
        File historyFile = tmp.createTemporaryFile();
        File searchFile = tmp.createTemporaryFile();

        try (Connection connection = getConnection(tis, metadata, context)) {

            EmbeddedDocumentExtractor extractor = context.get(EmbeddedDocumentExtractor.class,
                    new ParsingEmbeddedDocumentExtractor(context));

            List<ResumedVisit> resumedHistory = getResumedHistory(connection, metadata, context);
            List<Visit> history = getHistory(connection, metadata, context);
            List<Download> downloads = getDownloads(connection, metadata, context);
            List<Search> searches = getSearchTerms(connection, metadata, context);

            if (extractor.shouldParseEmbedded(metadata)) {

                try (FileOutputStream tmpDownloadsFile = new FileOutputStream(downloadsFile)) {

                    ToXMLContentHandler downloadsHandler = new ToXMLContentHandler(tmpDownloadsFile, "UTF-8");
                    Metadata downloadsMetadata = new Metadata();
                    downloadsMetadata.add(StandardParser.INDEXER_CONTENT_TYPE, CHROME_DOWNLOADS.toString());
                    downloadsMetadata.add(TikaCoreProperties.RESOURCE_NAME_KEY, "Chrome Downloads");
                    downloadsMetadata.add(ExtraProperties.ITEM_VIRTUAL_ID, String.valueOf(0));
                    downloadsMetadata.set(BasicProps.HASCHILD, "true");
                    downloadsMetadata.set(ExtraProperties.DECODED_DATA, Boolean.TRUE.toString());

                    parseChromeDownloads(downloadsHandler, downloadsMetadata, context, downloads);

                    try (FileInputStream fis = new FileInputStream(downloadsFile)) {
                        extractor.parseEmbedded(fis, handler, downloadsMetadata, true);
                    }
                }

                int i = 0;

                for (Download d : downloads) {

                    if (!extractEntries)
                        break;

                    i++;
                    Metadata metadataDownload = new Metadata();

                    metadataDownload.add(StandardParser.INDEXER_CONTENT_TYPE, CHROME_DOWNLOADS_REG.toString());
                    metadataDownload.add(TikaCoreProperties.RESOURCE_NAME_KEY, "Chrome Download Entry " + i);
                    metadataDownload.add(ExtraProperties.URL, d.getUrlFromDownload());
                    metadataDownload.add(ExtraProperties.LOCAL_PATH, d.getDownloadedLocalPath());
                    metadataDownload.set(TikaCoreProperties.CREATED, d.getDownloadedDate());
                    metadataDownload.set(ExtraProperties.DOWNLOAD_DATE, d.getDownloadedDate());
                    if (d.getTotalBytes() != null)
                        metadataDownload.add(ExtraProperties.DOWNLOAD_TOTAL_BYTES, d.getTotalBytes().toString());
                    if (d.getReceivedBytes() != null)
                        metadataDownload.add(ExtraProperties.DOWNLOAD_RECEIVED_BYTES, d.getReceivedBytes().toString());
                    metadataDownload.add(ExtraProperties.PARENT_VIRTUAL_ID, String.valueOf(0));
                    metadataDownload.set(BasicProps.LENGTH, "");
                    metadataDownload.set(ExtraProperties.DECODED_DATA, Boolean.TRUE.toString());

                    extractor.parseEmbedded(new EmptyInputStream(), handler, metadataDownload, true);
                }

                try (FileOutputStream tmpHistoryFile = new FileOutputStream(historyFile)) {

                    ToXMLContentHandler historyHandler = new ToXMLContentHandler(tmpHistoryFile, "UTF-8");
                    Metadata historyMetadata = new Metadata();
                    historyMetadata.add(StandardParser.INDEXER_CONTENT_TYPE, CHROME_HISTORY.toString());
                    historyMetadata.add(TikaCoreProperties.RESOURCE_NAME_KEY, "Chrome History");
                    historyMetadata.add(ExtraProperties.ITEM_VIRTUAL_ID, String.valueOf(1));
                    historyMetadata.set(BasicProps.HASCHILD, "true");
                    historyMetadata.set(ExtraProperties.DECODED_DATA, Boolean.TRUE.toString());

                    parseChromeResumedHistory(historyHandler, historyMetadata, context, resumedHistory);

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

                    metadataHistory.add(StandardParser.INDEXER_CONTENT_TYPE, CHROME_HISTORY_REG.toString());
                    metadataHistory.add(TikaCoreProperties.RESOURCE_NAME_KEY, "Chrome History Entry " + i);
                    metadataHistory.add(TikaCoreProperties.TITLE, h.getTitle());
                    metadataHistory.set(ExtraProperties.ACCESSED, h.getVisitDate());
                    metadataHistory.set(ExtraProperties.VISIT_DATE, h.getVisitDate());
                    metadataHistory.add(ExtraProperties.URL, h.getUrl());
                    metadataHistory.add(ExtraProperties.PARENT_VIRTUAL_ID, String.valueOf(1));
                    metadataHistory.set(BasicProps.LENGTH, "");
                    metadataHistory.set(ExtraProperties.DECODED_DATA, Boolean.TRUE.toString());

                    extractor.parseEmbedded(new EmptyInputStream(), handler, metadataHistory, true);
                }

                try (FileOutputStream tmpSearchesFile = new FileOutputStream(searchFile)) {

                    ToXMLContentHandler searchesHandler = new ToXMLContentHandler(tmpSearchesFile, "UTF-8");
                    Metadata searchesMetadata = new Metadata();
                    searchesMetadata.add(StandardParser.INDEXER_CONTENT_TYPE, CHROME_SEARCHES.toString());
                    searchesMetadata.add(TikaCoreProperties.RESOURCE_NAME_KEY, "Chrome Searches");
                    searchesMetadata.add(ExtraProperties.ITEM_VIRTUAL_ID, String.valueOf(0));
                    searchesMetadata.set(BasicProps.HASCHILD, "false");
                    searchesMetadata.set(ExtraProperties.DECODED_DATA, Boolean.TRUE.toString());

                    parseChromeSearches(searchesHandler, searchesMetadata, context, searches);

                    try (FileInputStream fis = new FileInputStream(searchFile)) {
                        extractor.parseEmbedded(fis, handler, searchesMetadata, true);
                    }
                }
            }

        } catch (Exception e) {

            sqliteParser.parse(tis, handler, metadata, context);

            throw new TikaException("SQLite parsing exception", e);

        } finally {
            tmp.close();
        }
    }

    private void parseChromeDownloads(ContentHandler handler, Metadata metadata, ParseContext context,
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
            xHandler.characters("Chrome Downloaded Files");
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
            xHandler.characters("DOWNLOADED FILE");
            xHandler.endElement("th");

            xHandler.startElement("th");
            xHandler.characters("RECEIVED BYTES");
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

                xHandler.startElement("td");
                xHandler.characters(d.getReceivedBytes() != null ? d.getReceivedBytes().toString() : "-");
                xHandler.endElement("td");

                xHandler.startElement("td");
                xHandler.characters(d.getTotalBytes() != null ? d.getTotalBytes().toString() : "-");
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

    private void parseChromeResumedHistory(ContentHandler handler, Metadata metadata, ParseContext context,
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
            xHandler.characters("Chrome Visited Sites Resumed History");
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

    private void parseChromeSearches(ContentHandler handler, Metadata metadata, ParseContext context,
            List<Search> searches) throws IOException, SAXException, TikaException {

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
            xHandler.characters("Chrome Searches Terms");
            xHandler.endElement("h2");
            xHandler.startElement("br");
            xHandler.startElement("br");

            xHandler.startElement("table");

            xHandler.startElement("tr");

            xHandler.startElement("th");
            xHandler.characters("");
            xHandler.endElement("th");

            xHandler.startElement("th");
            xHandler.characters("LAST SEARCH DATE (UTC)");
            xHandler.endElement("th");

            xHandler.startElement("th");
            xHandler.characters("SEARCH TERMS");
            xHandler.endElement("th");

            xHandler.startElement("th");
            xHandler.characters("TITLE");
            xHandler.endElement("th");

            xHandler.startElement("th");
            xHandler.characters("URL");
            xHandler.endElement("th");

            xHandler.endElement("tr");

            int i = 1;

            for (Search s : searches) {
                xHandler.startElement("tr");

                xHandler.startElement("td");
                xHandler.characters(Integer.toString(i));
                xHandler.endElement("td");

                xHandler.startElement("td");
                xHandler.characters(s.getLastVisitDateAsString());
                xHandler.endElement("td");

                xHandler.startElement("td");
                xHandler.characters(s.getTerms());
                xHandler.endElement("td");

                xHandler.startElement("td");
                xHandler.characters(s.getTitle());
                xHandler.endElement("td");

                xHandler.startElement("td");
                xHandler.characters(s.getUrl());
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
            // The chrome visits.visit_time is in (the number of) microseconds since January
            // 1, 1601 UTC
            // java Date use epoch time in milliseconds
            String sql = "SELECT urls.id, urls.title, urls.url, urls.visit_count, ((urls.last_visit_time/1000)-11644473600000) "
                    + "FROM urls "
                    + "ORDER BY urls.visit_count DESC;";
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
            // The chrome visits.visit_time is in (the number of) microseconds since January
            // 1, 1601 UTC
            // java Date use epoch time in milliseconds
            String sql = "SELECT visits.id, urls.title, ((visits.visit_time/1000)-11644473600000), urls.url "
                    + "FROM urls, visits "
                    + "WHERE urls.id = visits.url;";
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

    protected List<Download> getDownloads(Connection connection, Metadata metadata, ParseContext context)
            throws SQLException {
        List<Download> downloads = new ArrayList<Download>();

        Statement st = null;
        try {
            st = connection.createStatement();
            // The Chrome downloads.start_time is in (the number of) microseconds since
            // January 1, 1601 UTC
            // java Date use epoch time in milliseconds
            ResultSet rs = null;
            try {
                String sql = "SELECT downloads.id, ((downloads.start_time/1000)-11644473600000), downloads_url_chains.url, downloads.current_path, downloads.received_bytes, downloads.total_bytes "
                        + "FROM downloads, downloads_url_chains WHERE downloads.id = downloads_url_chains.id;";
                rs = st.executeQuery(sql);
            } catch (Exception e) {
                // Old Chrome versions
                String sql = "SELECT downloads.id, ((downloads.start_time/1000)-11644473600000), downloads.url, downloads.full_path, downloads.received_bytes, downloads.total_bytes "
                        + "FROM downloads;";
                rs = st.executeQuery(sql);
            }

            while (rs.next()) {
                downloads.add(new Download(String.valueOf(rs.getLong(1)), rs.getLong(2), rs.getString(3),
                        rs.getString(4), rs.getLong(6), rs.getLong(5)));
            }
        } finally {
            if (st != null)
                st.close();
        }
        return downloads;
    }

    protected List<Search> getSearchTerms(Connection connection, Metadata metadata, ParseContext context)
            throws SQLException {
        List<Search> searches = new ArrayList<Search>();

        Statement st = null;
        try {
            st = connection.createStatement();
            // The chrome visits.visit_time is in (the number of) microseconds since January
            // 1, 1601 UTC
            // java Date use epoch time in milliseconds
            String sql = "SELECT urls.id, ((urls.last_visit_time/1000)-11644473600000), term, urls.title, urls.url "
                    + "FROM urls, keyword_search_terms "
                    + "WHERE urls.id = keyword_search_terms.url_id "
                    + "ORDER BY urls.last_visit_time DESC;";
            ResultSet rs = st.executeQuery(sql);

            while (rs.next()) {
                searches.add(
                        new Search(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getString(5)));
            }
        } finally {
            if (st != null)
                st.close();
        }
        return searches;
    }

//    public static void main(String[] args) {
//
//        try {
//            String filepath = "/home/herrmann/Documents/BrowsersArtifacts/History";
//            InputStream input = new FileInputStream(filepath);
//            ChromeSqliteParser parser = new ChromeSqliteParser();
//            ParseContext context = new ParseContext();
//            ToXMLContentHandler handler = new ToXMLContentHandler(new FileOutputStream("/tmp/saida.html"), "UTF-8");
//            Metadata metadata = new Metadata();
//            metadata.add(StandardParser.INDEXER_CONTENT_TYPE,
//                    MediaType.application("x-chrome-sqlite").toString());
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
