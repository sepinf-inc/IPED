package iped.parsers.browsers.safari;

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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import iped.parsers.browsers.AbstractSqliteBrowserParser;
import iped.parsers.sqlite.SQLite3Parser;
import iped.parsers.standard.StandardParser;
import iped.properties.BasicProps;
import iped.properties.ExtraProperties;
import iped.utils.EmptyInputStream;

/**
 * Parser para histórico do Safari - SQLite3
 *
 * http://2016.padjo.org/tutorials/sqlite-your-browser-history/
 * https://stackoverflow.com/questions/34167003/what-format-is-the-safari-history-db-history-visits-visit-time-in
 * http://az4n6.blogspot.com/2014/07/safari-and-iphone-internet-history.html
 * 
 * @author Paulo César Herrmann Wanner <herrmann.pchw@pf.gov.br>
 */
public class SafariSqliteParser extends AbstractSqliteBrowserParser {

    /**
     * 
     */
    private static final long serialVersionUID = 1L;

    public static final MediaType SAFARI_SQLITE = MediaType.application("x-safari-sqlite");

    public static final MediaType SAFARI_HISTORY = MediaType.application("x-safari-history");

    public static final MediaType SAFARI_HISTORY_REG = MediaType.application("x-safari-history-registry");

    public static final MediaType SAFARI_DOWNLOADS = MediaType.application("x-safari-downloads");

    public static final MediaType SAFARI_DOWNLOADS_REG = MediaType.application("x-safari-downloads-registry");

    private static Set<MediaType> SUPPORTED_TYPES = MediaType.set(SAFARI_SQLITE);

    private static Logger LOGGER = LoggerFactory.getLogger(SafariSqliteParser.class);

    private SQLite3Parser sqliteParser = new SQLite3Parser();

    @Override
    public Set<MediaType> getSupportedTypes(ParseContext context) {
        return SUPPORTED_TYPES;
    }

    @Override
    public void parse(InputStream stream, ContentHandler handler, Metadata metadata, ParseContext context)
            throws IOException, SAXException, TikaException {

        TemporaryResources tmp = new TemporaryResources();
        File historyFile = tmp.createTemporaryFile();
        TikaInputStream tis = TikaInputStream.get(stream, tmp);

        try (Connection connection = getConnection(tis, metadata, context)) {
            EmbeddedDocumentExtractor extractor = context.get(EmbeddedDocumentExtractor.class,
                    new ParsingEmbeddedDocumentExtractor(context));

            List<SafariResumedVisit> resumedHistory = getResumedHistory(connection, metadata, context);
            List<SafariVisit> history = getHistory(connection, metadata, context);

            if (extractor.shouldParseEmbedded(metadata)) {
                try (FileOutputStream tmpHistoryFile = new FileOutputStream(historyFile)) {

                    ToXMLContentHandler historyHandler = new ToXMLContentHandler(tmpHistoryFile, "UTF-8");
                    Metadata historyMetadata = new Metadata();
                    historyMetadata.add(StandardParser.INDEXER_CONTENT_TYPE, SAFARI_HISTORY.toString());
                    historyMetadata.add(TikaCoreProperties.RESOURCE_NAME_KEY, "Safari History");
                    historyMetadata.add(ExtraProperties.ITEM_VIRTUAL_ID, String.valueOf(1));
                    historyMetadata.set(BasicProps.HASCHILD, "true");
                    historyMetadata.set(ExtraProperties.DECODED_DATA, Boolean.TRUE.toString());

                    parseSafariResumedHistory(historyHandler, historyMetadata, context, resumedHistory);

                    try (FileInputStream fis = new FileInputStream(historyFile)) {
                        extractor.parseEmbedded(fis, handler, historyMetadata, true);
                    }
                }

                int i = 0;

                for (SafariVisit h : history) {

                    if (!extractEntries)
                        break;

                    i++;
                    Metadata metadataHistory = new Metadata();

                    metadataHistory.add(StandardParser.INDEXER_CONTENT_TYPE, SAFARI_HISTORY_REG.toString());
                    metadataHistory.add(TikaCoreProperties.RESOURCE_NAME_KEY, "Safari History Entry " + i);
                    metadataHistory.add(TikaCoreProperties.TITLE, h.getTitle());
                    metadataHistory.set(ExtraProperties.ACCESSED, h.getVisitDate());
                    metadataHistory.set(ExtraProperties.VISIT_DATE, h.getVisitDate());
                    metadataHistory.add(ExtraProperties.URL, h.getUrl());
                    metadataHistory.add(ExtraProperties.PARENT_VIRTUAL_ID, String.valueOf(1));
                    metadataHistory.add((BasicProps.LENGTH), "");
                    metadataHistory.set(ExtraProperties.DECODED_DATA, Boolean.TRUE.toString());

                    extractor.parseEmbedded(new EmptyInputStream(), handler, metadataHistory, true);
                }
            }
        } catch (Exception e) {
            sqliteParser.parse(tis, handler, metadata, context);
            throw new TikaException("SQLite parsing exception", e);
        } finally {
            tmp.close();
        }

    }

    private void parseSafariResumedHistory(ContentHandler handler, Metadata metadata, ParseContext context,
            List<SafariResumedVisit> resumedHistory) throws IOException, SAXException, TikaException {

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
            xHandler.characters("Safari Visited Sites Resumed History");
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

            for (SafariResumedVisit h : resumedHistory) {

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

    protected List<SafariResumedVisit> getResumedHistory(Connection connection, Metadata metadata, ParseContext context)
            throws SQLException {
        List<SafariResumedVisit> resumedHistory = new ArrayList<SafariResumedVisit>();

        Statement st = null;
        try {
            st = connection.createStatement();
            // The safari history_items.visit_time is in (the number of) seconds since
            // January 1, 2001 UTC
            // To get a decent human value out of it, you must add 978307200 (the epoch for
            // 2001-01-01 00:00:00)
            // https://stackoverflow.com/questions/34167003/what-format-is-the-safari-history-db-history-visits-visit-time-in
            // java Date use epoch time in milliseconds
            String sql = "SELECT history_items.id, title, history_items.url, history_items.visit_count, ((latest + 978307200)*1000) "
                    + "FROM history_items "
                    + "INNER JOIN (SELECT history_item, title, MAX(visit_time) AS latest FROM history_visits GROUP BY history_item) "
                    + "ON history_items.id = history_item ORDER BY history_items.visit_count DESC";

            LOGGER.info("SQL Query: " + sql);
            ResultSet rs = st.executeQuery(sql);

            while (rs.next()) {
                // SafariVisits sv1 = new SafariVisits(rs.getLong(1), rs.getString(2),
                // rs.getString(3), rs.getLong(4), rs.getLong(5));
                // SafariVisits sv2 = new SafariVisits(rs.getLong(1), rs.getString(2),
                // rs.getString(3), rs.getLong(4), rs.getLong(5)*1000L);
                // SafariVisits sv3 = new SafariVisits(rs.getLong(1), rs.getString(2),
                // rs.getString(3), rs.getLong(4), rs.getLong(5)/1000);
                // LOGGER.info("ID: " + rs.getLong(1) + " TITLE: " + rs.getString(2) + " URL: "
                // + rs.getString(3) + " VISIT_COUNT: " + rs.getLong(4) + " VISIT_TIME: " +
                // rs.getLong(5));
                // LOGGER.info("SV1: " + sv1.getLastVisitDateAsString());
                // LOGGER.info("SV2: " + sv2.getLastVisitDateAsString());
                // LOGGER.info("SV3: " + sv3.getLastVisitDateAsString());
                resumedHistory.add(new SafariResumedVisit(rs.getLong(1), rs.getString(2), rs.getString(3),
                        rs.getLong(4), rs.getLong(5)));
            }
        } finally {
            if (st != null)
                st.close();
        }
        return resumedHistory;
    }

    protected List<SafariVisit> getHistory(Connection connection, Metadata metadata, ParseContext context)
            throws SQLException {
        List<SafariVisit> history = new ArrayList<SafariVisit>();

        Statement st = null;
        try {
            st = connection.createStatement();
            // The safari history_items.visit_time is in (the number of) seconds since
            // January 1, 2001 UTC
            // To get a decent human value out of it, you must add 978307200 (the epoch for
            // 2001-01-01 00:00:00)
            // https://stackoverflow.com/questions/34167003/what-format-is-the-safari-history-db-history-visits-visit-time-in
            // java Date use epoch time in milliseconds
            String sql = "SELECT history_visits.id, title, ((visit_time + 978307200)*1000), url "
                    + "FROM history_visits "
                    + "INNER JOIN history_items "
                    + "ON history_items.id = history_visits.history_item "
                    + "ORDER BY visit_time";
            ResultSet rs = st.executeQuery(sql);

            while (rs.next()) {
                history.add(new SafariVisit(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getString(4)));
            }
        } finally {
            if (st != null)
                st.close();
        }
        return history;
    }

}
