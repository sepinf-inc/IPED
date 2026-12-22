package iped.parsers.database;

import java.io.IOException;
import java.util.Collections;
import java.util.Set;

import org.apache.tika.annotation.TikaComponent;
import org.apache.tika.exception.EncryptedDocumentException;
import org.apache.tika.exception.TikaException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.Parser;
import org.apache.tika.parser.PasswordProvider;
import org.apache.tika.parser.microsoft.JackcessDateTimeExtractor;
import org.apache.tika.sax.ContentHandlerDecorator;
import org.apache.tika.sax.XHTMLContentHandler;
import org.xml.sax.Attributes;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.AttributesImpl;

import com.healthmarketscience.jackcess.Database;
import com.healthmarketscience.jackcess.DatabaseBuilder;
import com.healthmarketscience.jackcess.crypt.CryptCodecProvider;
import com.healthmarketscience.jackcess.util.LinkResolver;

/**
 * Parser of MS Access databases. It is the JackcessParser of Tika with another
 * extractor, which keeps the time of the Date/Time values: the tables, the
 * queries, the embedded documents and the metadata are extracted by the code of
 * Tika.
 * <p>
 * The database is opened here, as JackcessParser does, because that parser
 * creates its extractor itself.
 */
@TikaComponent(name = "iped-jackcess-parser", spi = false)
public class MSAccessParser implements Parser {

    private static final long serialVersionUID = 3632017735942270182L;

    public static final String ACCESS_MIME_TYPE = "application/x-msaccess";

    private static final Set<MediaType> SUPPORTED_TYPES = Collections.singleton(MediaType.parse(ACCESS_MIME_TYPE));

    // A linked table names a file of the machine where the database was used: it
    // must never be opened in the machine that processes the evidence.
    private static final LinkResolver IGNORE_LINK_RESOLVER = (database, fileName) -> {
        throw new IOException("Linked databases are not opened");
    };

    @Override
    public Set<MediaType> getSupportedTypes(ParseContext context) {
        return SUPPORTED_TYPES;
    }

    @Override
    public void parse(TikaInputStream stream, ContentHandler handler, Metadata metadata, ParseContext context)
            throws IOException, SAXException, TikaException {

        XHTMLContentHandler xhtml = new XHTMLContentHandler(new TableNameHandler(handler), metadata, context);
        xhtml.startDocument();

        String password = null;
        PasswordProvider passwordProvider = context.get(PasswordProvider.class);
        if (passwordProvider != null) {
            password = passwordProvider.getPassword(metadata);
        }
        Database database = null;
        try {
            // the codec provider gives a wrong password error, instead of a missing codec one
            CryptCodecProvider codecProvider = password == null ? new CryptCodecProvider() : new CryptCodecProvider(password);
            database = new DatabaseBuilder(stream.getFile()).setCodecProvider(codecProvider).setReadOnly(true).open();
            database.setLinkResolver(IGNORE_LINK_RESOLVER);
            new JackcessDateTimeExtractor(metadata, context).parse(database, xhtml);

        } catch (IOException e) {
            String message = e.getMessage();
            if (message != null && (message.startsWith("invalid page number ") || message.startsWith("Invalid usage map row "))) {
                throw new TikaException("Corrupt Access database: " + message, e);
            }
            throw e;
        } catch (IndexOutOfBoundsException e) {
            throw new TikaException("Corrupt Access database: " + e.getMessage(), e);
        } catch (IllegalStateException e) {
            if (e.getMessage() != null && e.getMessage().contains("Incorrect password")) {
                throw new EncryptedDocumentException(e);
            }
            throw e;
        } finally {
            if (database != null) {
                try {
                    database.close();
                } catch (IOException e) {
                    // nothing to do
                }
            }
        }
        xhtml.endDocument();
    }

    /**
     * Writes the name of each table as its caption. The extractor of Tika puts the
     * name only in an attribute of the table, which is not part of the text.
     */
    private static class TableNameHandler extends ContentHandlerDecorator {

        TableNameHandler(ContentHandler handler) {
            super(handler);
        }

        @Override
        public void startElement(String uri, String localName, String name, Attributes atts) throws SAXException {
            super.startElement(uri, localName, name, atts);
            String tableName = "table".equals(localName) ? atts.getValue("name") : null;
            if (tableName != null) {
                super.startElement(uri, "caption", "caption", new AttributesImpl());
                super.characters(tableName.toCharArray(), 0, tableName.length());
                super.endElement(uri, "caption", "caption");
                super.characters(new char[] { '\n' }, 0, 1);
            }
        }
    }

}
