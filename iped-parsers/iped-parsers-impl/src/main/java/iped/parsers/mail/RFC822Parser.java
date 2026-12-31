/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package iped.parsers.mail;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.SequenceInputStream;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.apache.james.mime4j.MimeException;
import org.apache.james.mime4j.codec.DecodeMonitor;
import org.apache.james.mime4j.codec.DecoderUtil;
import org.apache.james.mime4j.dom.address.Address;
import org.apache.james.mime4j.dom.address.AddressList;
import org.apache.james.mime4j.dom.address.Mailbox;
import org.apache.james.mime4j.dom.address.MailboxList;
import org.apache.james.mime4j.dom.field.AddressListField;
import org.apache.james.mime4j.dom.field.ContentDispositionField;
import org.apache.james.mime4j.dom.field.ContentTypeField;
import org.apache.james.mime4j.dom.field.DateTimeField;
import org.apache.james.mime4j.dom.field.MailboxListField;
import org.apache.james.mime4j.dom.field.ParsedField;
import org.apache.james.mime4j.dom.field.UnstructuredField;
import org.apache.james.mime4j.field.LenientFieldParser;
import org.apache.james.mime4j.parser.MimeStreamParser;
import org.apache.james.mime4j.stream.BodyDescriptor;
import org.apache.james.mime4j.stream.Field;
import org.apache.james.mime4j.stream.MimeConfig;
import org.apache.james.mime4j.util.CharsetUtil;
import org.apache.commons.io.IOUtils;
import org.apache.poi.util.ReplacingInputStream;
import org.apache.tika.annotation.TikaComponent;
import org.apache.tika.exception.TikaException;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.extractor.ParsingEmbeddedDocumentExtractor;
import org.apache.tika.io.BoundedInputStream;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Message;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.Property;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.AbstractParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.XHTMLContentHandler;
import org.apache.tika.utils.TikaDates;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import com.dd.plist.NSArray;
import com.dd.plist.NSDate;
import com.dd.plist.NSDictionary;
import com.dd.plist.NSNumber;
import com.dd.plist.NSObject;
import com.dd.plist.NSString;
import com.dd.plist.PropertyListParser;

import iped.data.IItemReader;
import iped.parsers.standard.StandardParser;
import iped.parsers.util.EmbeddedDocuments;
import iped.parsers.util.Messages;
import iped.parsers.util.MetadataUtil;
import iped.parsers.util.Util;
import iped.properties.BasicProps;
import iped.properties.ExtraProperties;
import iped.search.IItemSearcher;
import iped.utils.DateUtil;
import iped.utils.StringUtil;

/**
 * Uses apache-mime4j to parse emails. Each part is treated with the
 * corresponding parser and displayed within elements.
 * <p>
 * A MimeEntityConfig object can be passed in the parsing context to better
 * control the parsing process.
 * 
 * @author jnioche@digitalpebble.com
 * @author Nassif (better attachment handling and name decoding)
 */
@TikaComponent(name = "iped-rfc822-parser", spi = false)
public class RFC822Parser extends AbstractParser {

    /** Serial version UID */
    private static final long serialVersionUID = -5504243905998074168L;

    private static final Set<MediaType> SUPPORTED_TYPES = getTypes();

    private static final int UTF8_LOOKAHEAD = 1 << 20;

    private static final Logger LOGGER = LoggerFactory.getLogger(RFC822Parser.class);

    // longest first line taken as the number of bytes of the message of an emlx file
    private static final int EMLX_COUNT_LINE_MAX = 11;
    private static final byte[] PLIST_START = "<?xml".getBytes(StandardCharsets.US_ASCII);
    private static final int EMLX_PLIST_MAX_SIZE = 1 << 20;

    /**
     * Prefix of the properties that Apple Mail writes after the message.
     */
    public static final String EMLX_PREFIX = "emlx:";

    public static final MediaType RFC822_MAC_MIME = MediaType.parse("message/x-rfc822-mac");
    public static final MediaType RFC822_PARTIAL0_MIME = MediaType.parse("message/rfc822-partial");
    public static final MediaType RFC822_PARTIAL1_MIME = MediaType.parse("message/x-emlx-partial");

    private static Set<MediaType> getTypes() {
        HashSet<MediaType> supportedTypes = new HashSet<MediaType>();
        supportedTypes.add(MediaType.parse("message/rfc822")); //$NON-NLS-1$
        supportedTypes.add(MediaType.parse("message/x-emlx")); //$NON-NLS-1$
        return supportedTypes;
    }

    @Override
    public Set<MediaType> getSupportedTypes(ParseContext context) {
        return SUPPORTED_TYPES;
    }

    @Override
    public void parse(TikaInputStream stream, ContentHandler handler, Metadata metadata, ParseContext context)
            throws IOException, SAXException, TikaException {
        // Get the mime4j configuration, or use a default one
        MimeConfig config = new MimeConfig.Builder().setMaxLineLen(100000).setMaxHeaderLen(100000).build();
        config = context.get(MimeConfig.class, config);

        MimeStreamParser parser = new MimeStreamParser(config);
        XHTMLContentHandler xhtml = new XHTMLContentHandler(handler, metadata);

        MailContentHandler mch = new MailContentHandler(parser, xhtml, metadata, context, config.isStrictParsing());

        parser.setContentHandler(mch);
        parser.setContentDecoding(true);
        
        TikaInputStream tstream = stream;
        // the message of an Apple Mail file, without what is written before and after it
        InputStream message = stripEmlxFraming(stream);
        if (RFC822_MAC_MIME.toString().equals(metadata.get(StandardParser.INDEXER_CONTENT_TYPE))) {
            tstream = TikaInputStream.get(
                    new ReplacingInputStream(new ReplacingInputStream(message, "\r\n", "\n"), "\r", "\n"));
            message = tstream;
        }

        try {
            parser.parse(message);
            if (message instanceof BoundedInputStream) {
                addEmlxProperties((BoundedInputStream) message, stream, metadata);
            }

        } catch (IOException e) {
            tstream.throwIfCauseOf(e);
            throw new TikaException("Failed to parse an email message", e); //$NON-NLS-1$

        } catch (MimeException e) {
            // Unwrap the exception in case it was not thrown by mime4j
            Throwable cause = e.getCause();
            if (cause instanceof TikaException) {
                throw (TikaException) cause;
            } else if (cause instanceof SAXException) {
                throw (SAXException) cause;
            } else {
                throw new TikaException("Failed to parse an email message", e); //$NON-NLS-1$
            }
        } finally {
            metadata.set(ExtraProperties.MESSAGE_ATTACHMENT_COUNT, mch.attachmentCount);
        }
    }

    /**
     * An Apple Mail file (.emlx) is a line with the number of bytes of the message,
     * the message and a property list written by the application. Consumes that
     * line, if the stream starts with one, and limits the stream to the message
     * when the property list really starts where the line says. Based on the
     * RFC822Parser of Tika.
     *
     * @return the stream of the message, to be given to mime4j. It is a
     *         {@link BoundedInputStream} when the property list was found.
     */
    public static InputStream stripEmlxFraming(TikaInputStream tis) throws IOException {
        byte[] head = new byte[EMLX_COUNT_LINE_MAX];
        int n = tis.peek(head);
        long count = 0;
        int digits = 0;
        boolean padding = false;
        int lineLength = -1;
        for (int i = 0; i < n; i++) {
            int c = head[i];
            if (c >= '0' && c <= '9' && !padding) {
                count = count * 10 + (c - '0');
                digits++;
            } else if (c == ' ' && digits > 0) {
                padding = true;
            } else if (c == '\n' && digits > 0) {
                lineLength = i + 1;
                break;
            } else {
                break;
            }
        }
        if (lineLength < 0) {
            return tis;
        }
        boolean verified = plistStartsAt(tis, lineLength + count);
        IOUtils.skipFully(tis, lineLength);
        return verified ? new BoundedInputStream(count, tis) : tis;
    }

    private static boolean plistStartsAt(TikaInputStream tis, long offset) {
        // must run before any byte is consumed
        try (SeekableByteChannel channel = tis.getSeekableByteChannel()) {
            if (offset + PLIST_START.length > channel.size()) {
                return false;
            }
            ByteBuffer buffer = ByteBuffer.allocate(PLIST_START.length);
            channel.position(offset);
            while (buffer.hasRemaining() && channel.read(buffer) != -1) {
                // fill
            }
            return !buffer.hasRemaining() && Arrays.equals(buffer.array(), PLIST_START);
        } catch (IOException e) {
            // it can not be checked: the stream is not cut
            return false;
        }
    }

    /**
     * Reads the property list that follows the message of an Apple Mail file and
     * keeps its values (date received, flags, mailbox...) as metadata.
     */
    private static void addEmlxProperties(BoundedInputStream message, TikaInputStream stream, Metadata metadata) {
        try {
            // what the parser did not read of the message, if anything
            message.transferTo(OutputStream.nullOutputStream());
            byte[] plist = stream.readNBytes(EMLX_PLIST_MAX_SIZE);
            NSObject root = PropertyListParser.parse(plist);
            if (root instanceof NSDictionary) {
                for (Map.Entry<String, NSObject> entry : ((NSDictionary) root).entrySet()) {
                    addEmlxProperty(metadata, EMLX_PREFIX + entry.getKey(), entry.getValue());
                }
            }
        } catch (Exception e) {
            LOGGER.warn("Error reading the properties of an emlx file: {}", e.toString());
        }
    }

    private static void addEmlxProperty(Metadata metadata, String name, NSObject value) {
        if (value instanceof NSArray) {
            for (NSObject item : ((NSArray) value).getArray()) {
                addEmlxProperty(metadata, name, item);
            }
        } else if (value instanceof NSDate) {
            metadata.add(name, DateUtil.dateToString(((NSDate) value).getDate()));
        } else if (value instanceof NSNumber && name.startsWith(EMLX_PREFIX + "date-")) {
            // seconds since 1970
            metadata.add(name, DateUtil.dateToString(new Date(((NSNumber) value).longValue() * 1000)));
        } else if (value instanceof NSNumber || value instanceof NSString) {
            metadata.add(name, value.toString());
        }
    }

    /**
     * Bridge between mime4j's content handler and the generic Sax content handler
     * used by Tika. See http://james.apache.org/mime4j/apidocs/org/apache
     * /james/mime4j/parser/ContentHandler.html
     */
    class MailContentHandler implements org.apache.james.mime4j.parser.ContentHandler {

        private boolean strictParsing = false;

        private XHTMLContentHandler handler;
        private ParseContext context;
        private Metadata metadata, submd;
        private String attachName;
        private boolean inPart = false, isAttach;
        private ParsingEmbeddedDocumentExtractor embeddedParser;
        private MimeStreamParser parser;
        private int attachmentCount = 0;
        private boolean partialEmlx = false;
        private String mailPath = "";

        MailContentHandler(MimeStreamParser parser, XHTMLContentHandler xhtml, Metadata metadata, ParseContext context,
                boolean strictParsing) {
            this.parser = parser;
            this.handler = xhtml;
            this.context = context;
            this.metadata = metadata;
            this.strictParsing = strictParsing;
            this.embeddedParser = ParsingEmbeddedDocumentExtractor.INSTANCE;

            IItemReader item = context.get(IItemReader.class);
            if (item != null) {
                mailPath = item.getPath().replace('\\', '/');
                partialEmlx = item.getName().matches("\\d+\\.partial\\.emlx(\\:DECOMP)?");
            }
        }

        @Override
        public void body(BodyDescriptor body, InputStream is) throws MimeException, IOException {
            // retorna parser para modo recursivo
            parser.setRecurse();

            EmbeddedDocumentExtractor extractor = context.get(EmbeddedDocumentExtractor.class, embeddedParser);
            IItemSearcher searcher = context.get(IItemSearcher.class);

            // use a different metadata object
            // in order to specify the mime type of the
            // sub part without damaging the main metadata

            submd.set(HttpHeaders.CONTENT_TYPE, body.getMimeType());
            submd.set(HttpHeaders.CONTENT_ENCODING, body.getCharset());

            String type = body.getMimeType();
            if (!isAttach) {
                if (attachName != null) {
                    isAttach = true;
                } else if (!"text/plain".equalsIgnoreCase(type) && !"text/html".equalsIgnoreCase(type)) {
                    // images (inline or not) and other mimes as attachs
                    isAttach = true;
                }
            }

            if (isAttach) {
                if (attachName == null) {
                    attachName = Messages.getString("RFC822Parser.UnNamed"); //$NON-NLS-1$
                }
                submd.set(TikaCoreProperties.RESOURCE_NAME_KEY, attachName);
            }

            try {
                if (isAttach) {
                    if (extractor.shouldParseEmbedded(submd, context)) {
                        attachmentCount++;

                        BufferedInputStream bis = new BufferedInputStream(is);
                        bis.mark(1);
                        if (!partialEmlx || bis.read() != -1) {
                            bis.reset();
                            submd.set(ExtraProperties.MESSAGE_IS_ATTACHMENT, Boolean.TRUE.toString());
                            EmbeddedDocuments.parseEmbedded(extractor, bis, handler, submd, context, true);
                            return;
                        }

                        if (searcher != null && metadata.get(ExtraProperties.LINKED_ITEMS) == null) {
                            List<String> pathParts = Arrays.asList(mailPath.split("/"));
                            String mailNumber = pathParts.get(pathParts.size() - 1).split("\\.")[0];
                            String pathPrefix = String.join("/", pathParts.subList(0, pathParts.size() - 2));

                            String query = BasicProps.PATH + ":\"" + searcher.escapeQuery(pathPrefix + "/Attachments/" + mailNumber) + "\"";
                            List<IItemReader> attachs = searcher.search(query);
                            for (IItemReader attach : attachs) {
                                // ignore folders, slacks and subitems
                                if (attach.isDir() || "slack".equals(attach.getType()) || attach.getPath().replace('\\', '/').replace(pathPrefix, "").contains(">>")) {
                                    continue;
                                }
                                // use hash so ReferencedBy tab works
                                metadata.add(ExtraProperties.LINKED_ITEMS, BasicProps.HASH + ":" + attach.getHash() + " && " + BasicProps.PATH + ":\"" + "Attachments\\/" + mailNumber + "\"");
                            }
                        }
                    }
                } else {
                    is = setUtf8IfDetected(is, body.getCharset(), submd);
                    if (metadata.get(ExtraProperties.MESSAGE_BODY) == null) {
                        BufferedInputStream bis = new BufferedInputStream(is, 1024 * 1024);
                        bis.mark(1024 * 1024);
                        Metadata previewMetadata = new Metadata();
                        if (submd.get(Util.KNOWN_CONTENT_ENCODING) != null) {
                            previewMetadata.set(Util.KNOWN_CONTENT_ENCODING, submd.get(Util.KNOWN_CONTENT_ENCODING));
                        }
                        String msg = Util.getContentPreview(bis, previewMetadata, type);
                        metadata.set(ExtraProperties.MESSAGE_BODY, msg);
                        bis.reset();
                        is = bis;
                    }
                    submd.set(StandardParser.INDEXER_CONTENT_TYPE, type);
                    EmbeddedDocuments.parseEmbedded(embeddedParser, is, handler, submd, context, false);
                }

            } catch (SAXException e) {
                throw new MimeException(e);
            }

        }

        /**
         * Header for the whole message or its parts
         * 
         * @see http ://james.apache.org/mime4j/apidocs/org/apache/james/mime4j/parser /
         *      Field.html
         **/
        @Override
        public void field(Field field) throws MimeException {

            Metadata metadata;
            // inPart indicates whether these metadata correspond to the
            // whole message or its parts
            if (!inPart)
                metadata = this.metadata;
            else
                metadata = submd;

            try {
                String fieldname = field.getName();
                ParsedField parsedField = LenientFieldParser.getParser().parse(field, DecodeMonitor.SILENT);
                if (fieldname.equalsIgnoreCase("From")) { //$NON-NLS-1$
                    MailboxListField fromField = (MailboxListField) parsedField;
                    MailboxList mailboxList = fromField.getMailboxList();
                    if (fromField.isValidField() && mailboxList != null) {
                        for (int i = 0; i < mailboxList.size(); i++) {
                            String from = StringUtil.decodeIfUtf8(getDisplayString(mailboxList.get(i)));
                            metadata.add(Message.MESSAGE_FROM, from);
                            metadata.add(TikaCoreProperties.CREATOR, from);
                        }
                    } else {
                        String from = stripOutFieldPrefix(field, "From:"); //$NON-NLS-1$
                        if (from.startsWith("<")) { //$NON-NLS-1$
                            from = from.substring(1);
                        }
                        if (from.endsWith(">")) { //$NON-NLS-1$
                            from = from.substring(0, from.length() - 1);
                        }
                        from = StringUtil.decodeIfUtf8(from);
                        metadata.add(Message.MESSAGE_FROM, from);
                        metadata.add(TikaCoreProperties.CREATOR, from);
                    }
                } else if (fieldname.equalsIgnoreCase("Subject")) { //$NON-NLS-1$
                    String subject = StringUtil.decodeIfUtf8(((UnstructuredField) parsedField).getValue());
                    metadata.set(TikaCoreProperties.TITLE, subject);
                    metadata.set(ExtraProperties.MESSAGE_SUBJECT, subject);

                } else if (fieldname.equalsIgnoreCase("To")) { //$NON-NLS-1$
                    processAddressList(metadata, parsedField, "To:", Message.MESSAGE_TO.getName());
                } else if (fieldname.equalsIgnoreCase("CC")) { //$NON-NLS-1$
                    processAddressList(metadata, parsedField, "Cc:", Message.MESSAGE_CC.getName());
                } else if (fieldname.equalsIgnoreCase("BCC")) { //$NON-NLS-1$
                    processAddressList(metadata, parsedField, "Bcc:", Message.MESSAGE_BCC.getName());
                } else if (fieldname.equalsIgnoreCase("Date")) { //$NON-NLS-1$
                    DateTimeField dateField = (DateTimeField) parsedField;
                    if (metadata.get(ExtraProperties.MESSAGE_DATE) == null) {
                        Date date = dateField.getDate();
                        if (date != null) {
                            metadata.set(ExtraProperties.MESSAGE_DATE, date);
                        } else {
                            // not a date for mime4j: tries the other formats known by Tika
                            // and keeps the header as it was written
                            String body = field.getBody().trim();
                            String lenient = TikaDates.toMetadataString(body);
                            if (lenient != null) {
                                metadata.set(ExtraProperties.MESSAGE_DATE, lenient);
                            }
                            if (!inPart && !body.isEmpty()) {
                                metadata.add(Message.MESSAGE_RAW_HEADER_PREFIX + "Date", body);
                            }
                        }
                    }

                } else if (fieldname.equalsIgnoreCase("Content-Type")) { //$NON-NLS-1$
                    ContentTypeField ctField = (ContentTypeField) parsedField;
                    if (attachName == null)
                        attachName = ctField.getParameter("name"); //$NON-NLS-1$

                    if (attachName == null)
                        attachName = getRFC2231Value("name", ctField.getParameters()); //$NON-NLS-1$

                    if (ctField.isMimeType("message/rfc822")) { //$NON-NLS-1$
                        // configura parser para não interpretar emails anexos
                        parser.setFlat();
                        if (attachName == null)
                            attachName = Messages.getString("RFC822Parser.AttachedEmail"); //$NON-NLS-1$

                    }

                } else if (fieldname.equalsIgnoreCase("Content-Disposition")) { //$NON-NLS-1$
                    ContentDispositionField ctField = (ContentDispositionField) parsedField;
                    isAttach = ctField.isAttachment();
                    if (isAttach || ctField.isInline()) {
                        String fileName = ctField.getFilename();
                        if (fileName == null)
                            fileName = getRFC2231Value("filename", ctField.getParameters()); //$NON-NLS-1$
                        if (attachName == null)
                            attachName = fileName;

                    }
                    // RFC 2183: the dates of the attached file in the file system of the sender
                    setAttachmentDate(ctField, "creation-date", TikaCoreProperties.CREATED);
                    setAttachmentDate(ctField, "modification-date", TikaCoreProperties.MODIFIED);
                    setAttachmentDate(ctField, "read-date", ExtraProperties.ACCESSED);
                } else if (!inPart && MetadataUtil.isToAddRawMailHeader(parsedField.getName())) {
                    /* Issue #65 - Store all email headers as metadata */
                    String value;
                    if (parsedField instanceof UnstructuredField) {
                        value = ((UnstructuredField) parsedField).getValue();
                    } else {
                        value = DecoderUtil.decodeEncodedWords(field.getBody(), DecodeMonitor.SILENT);
                    }
                    metadata.add(Message.MESSAGE_RAW_HEADER_PREFIX + parsedField.getName(), value);
                }
            } catch (RuntimeException me) {
                if (strictParsing) {
                    throw me;
                }
            }
        }

        /**
         * Checks if a body declared (or defaulted) as a single byte western charset is
         * actually UTF-8, strictly validating up to its first 1MB (the remaining
         * content, if any, is assumed to use the same encoding). If so, UTF-8 is set
         * as the known encoding, because encoding detectors only sample the beginning
         * of the content, which may be only ASCII, or trust a wrong HTML meta tag.
         */
        private InputStream setUtf8IfDetected(InputStream is, String charset, Metadata submd) throws IOException {
            if (!StringUtil.isSingleByteWesternCharset(charset)) {
                return is;
            }
            byte[] head = is.readNBytes(UTF8_LOOKAHEAD);
            if (StringUtil.isValidUtf8(head, 0, head.length, head.length == UTF8_LOOKAHEAD)) {
                submd.set(HttpHeaders.CONTENT_ENCODING, StandardCharsets.UTF_8.name());
                submd.set(Util.KNOWN_CONTENT_ENCODING, StandardCharsets.UTF_8.name());
            }
            return new SequenceInputStream(new ByteArrayInputStream(head), is);
        }

        private String getRFC2231Value(String paramName, Map<String, String> params) {
            TreeMap<Integer, String> paramFrags = new TreeMap<Integer, String>();
            String charset = "windows-1252"; //$NON-NLS-1$
            String[] keys = params.keySet().toArray(new String[0]);
            Arrays.sort(keys);
            for (String key : keys)
                if (key.startsWith(paramName + "*")) { //$NON-NLS-1$
                    String value = params.get(key);
                    if (key.indexOf("*") == key.length() - 1) { //$NON-NLS-1$
                        charset = value.substring(0, value.indexOf("'")); //$NON-NLS-1$
                        value = value.substring(value.lastIndexOf("'") + 1); //$NON-NLS-1$
                        paramFrags.put(0, decodeRFC2231Bytes(value, charset));
                        break;
                    } else {
                        int frag = Integer.valueOf(key.split("\\*")[1]); //$NON-NLS-1$
                        if (frag == 0 && key.endsWith("*")) { //$NON-NLS-1$
                            charset = value.substring(0, value.indexOf("'")); //$NON-NLS-1$
                            value = value.substring(value.lastIndexOf("'") + 1); //$NON-NLS-1$
                        }
                        if (key.endsWith("*")) //$NON-NLS-1$
                            paramFrags.put(frag, decodeRFC2231Bytes(value, charset));
                        else
                            paramFrags.put(frag, value);
                    }

                }
            if (paramFrags.size() == 0)
                return null;

            String value = ""; //$NON-NLS-1$
            for (String frag : paramFrags.values())
                value += frag;

            return value;

        }

        private String decodeRFC2231Bytes(String value, final String charset) {
            byte[] b = new byte[value.length()];
            int i, bi;
            for (i = 0, bi = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                if (c == '%') {
                    String hex = value.substring(i + 1, i + 3);
                    c = (char) Integer.parseInt(hex, 16);
                    i += 2;
                }
                b[bi++] = (byte) c;
            }
            return new String(b, 0, bi, CharsetUtil.lookup(charset));
        }

        private void processAddressList(Metadata metadata, ParsedField field, String addressListType,
                String metadataField) throws MimeException {
            AddressListField toField = (AddressListField) field;
            if (toField.isValidField()) {
                AddressList addressList = toField.getAddressList();
                for (int i = 0; i < addressList.size(); ++i) {
                    String recipient = StringUtil.decodeIfUtf8(getDisplayString(addressList.get(i)));
                    metadata.add(metadataField, recipient);
                    MetadataUtil.fillRecipientAddress(metadata, recipient);
                }
            } else {
                String to = stripOutFieldPrefix(field, addressListType);
                for (String eachTo : to.split(",")) { //$NON-NLS-1$
                    String recipient = StringUtil.decodeIfUtf8(eachTo.trim());
                    metadata.add(metadataField, recipient);
                    MetadataUtil.fillRecipientAddress(metadata, recipient);
                }
            }
        }

        private String getDisplayString(Address address) {
            if (address instanceof Mailbox) {
                Mailbox mailbox = (Mailbox) address;
                String name = mailbox.getName();
                if (name != null && name.length() > 0) {
                    name = DecoderUtil.decodeEncodedWords(name, DecodeMonitor.SILENT);
                    return name + " <" + mailbox.getAddress() + ">"; //$NON-NLS-1$ //$NON-NLS-2$
                } else {
                    // return mailbox.getAddress();
                    return DecoderUtil.decodeEncodedWords(mailbox.getAddress(), DecodeMonitor.SILENT);
                }
            } else {
                return address.toString();
            }
        }

        @Override
        public void preamble(InputStream is) throws MimeException, IOException {
        }

        @Override
        public void raw(InputStream is) throws MimeException, IOException {
        }

        @Override
        public void startBodyPart() throws MimeException {
            inPart = true;
        }

        @Override
        public void endBodyPart() throws MimeException {
            inPart = false;
        }

        @Override
        public void endHeader() throws MimeException {
            if (attachName != null) {
                attachName = StringUtil.decodeIfUtf8(DecoderUtil.decodeEncodedWords(attachName, DecodeMonitor.SILENT));
            }
        }

        @Override
        public void startMessage() throws MimeException {
            try {
                handler.startDocument();
            } catch (SAXException e) {
                throw new MimeException(e);
            }
        }

        @Override
        public void endMessage() throws MimeException {
            try {
                handler.endDocument();
            } catch (SAXException e) {
                throw new MimeException(e);
            }
        }

        @Override
        public void endMultipart() throws MimeException {
        }

        @Override
        public void epilogue(InputStream is) throws MimeException, IOException {
        }

        @Override
        public void startHeader() throws MimeException {
            submd = new Metadata();
            attachName = null;
            isAttach = false;
        }

        @Override
        public void startMultipart(BodyDescriptor descr) throws MimeException {
        }

        private void setAttachmentDate(ContentDispositionField field, String parameter, Property property) {
            String value = field.getParameter(parameter);
            if (value != null) {
                String date = TikaDates.toMetadataString(value);
                if (date != null) {
                    submd.set(property, date);
                }
            }
        }

        private String stripOutFieldPrefix(Field field, String fieldname) {
            String temp = field.getRaw().toString();
            int loc = fieldname.length();
            while (temp.charAt(loc) == ' ') {
                loc++;
            }
            return temp.substring(loc);
        }

    }

}
