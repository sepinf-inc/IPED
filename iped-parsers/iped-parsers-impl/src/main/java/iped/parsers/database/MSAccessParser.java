package iped.parsers.database;

import java.io.File;
import java.io.IOException;
import java.nio.channels.ClosedChannelException;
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
import org.apache.tika.sax.XHTMLContentHandler;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import com.healthmarketscience.jackcess.Database;
import com.healthmarketscience.jackcess.DatabaseBuilder;
import com.healthmarketscience.jackcess.IndexCursor;
import com.healthmarketscience.jackcess.crypt.CryptCodecProvider;
import com.healthmarketscience.jackcess.crypt.InvalidCredentialsException;
import com.healthmarketscience.jackcess.impl.CodecProvider;
import com.healthmarketscience.jackcess.util.LinkResolver;

/**
 * Parser of MS Access databases. It opens them like the JackcessParser of Tika,
 * but with another extractor, because the one of Tika loses part of the content
 * and JackcessParser creates it itself.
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

        XHTMLContentHandler xhtml = new XHTMLContentHandler(handler, metadata, context);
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
            MSAccessExtractor extractor = new MSAccessExtractor(xhtml, metadata, context);
            File file = stream.getFile();
            CodecProvider pageChecker = (channel, charset) -> new MSAccessPageChecker(
                    codecProvider.createHandler(channel, charset), channel, file.length(), extractor);
            database = open(new DatabaseBuilder(file).setCodecProvider(pageChecker).setReadOnly(true), extractor);
            database.setLinkResolver(IGNORE_LINK_RESOLVER);
            extractor.extract(database);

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
            close(database);
        }
        xhtml.endDocument();
    }

    /**
     * Opens the database. If an index of its catalog is damaged, the catalog can
     * still be read without it.
     */
    private static Database open(DatabaseBuilder builder, MSAccessExtractor extractor) throws IOException {
        Database database = null;
        try {
            database = builder.open();
            database.getTableNames();
            // the other index is used for calculated columns and attachments, for example
            IndexCursor ids = database.getSystemTable("MSysObjects").newCursor().setIndexByColumnNames("Id")
                    .toIndexCursor();
            while (ids.moveToNextRow()) {
                // only to see if it can be read
            }
        } catch (ClosedChannelException | InvalidCredentialsException e) {
            // the parsing was interrupted, or the password is wrong
            throw e;
        } catch (IOException | RuntimeException e) {
            try {
                Database databaseWithoutIndex = builder.setIgnoreBrokenSystemCatalogIndex(true).open();
                close(database);
                database = databaseWithoutIndex;
            } catch (IOException | RuntimeException e2) {
                if (database == null) {
                    throw e;
                }
            }
            extractor.addError(e);
        }
        return database;
    }

    private static void close(Database database) {
        if (database != null) {
            try {
                database.close();
            } catch (IOException e) {
                // nothing to do
            }
        }
    }

}
