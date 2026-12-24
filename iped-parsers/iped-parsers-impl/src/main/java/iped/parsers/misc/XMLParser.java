/*
 * Copyright 2012-2014, Luis Filipe da Cruz Nassif
 * 
 * This file is part of Indexador e Processador de Evidências Digitais (IPED).
 *
 * IPED is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * IPED is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with IPED.  If not, see <http://www.gnu.org/licenses/>.
 */
package iped.parsers.misc;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import org.apache.tika.annotation.TikaComponent;
import org.apache.tika.exception.TikaException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.DublinCore;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.html.HtmlMapper;
import org.apache.tika.parser.html.JsoupFilter;
import org.apache.tika.parser.html.IdentityHtmlMapper;
import org.apache.tika.parser.xml.DcXMLParser;
import org.apache.tika.sax.ContentHandlerDecorator;
import org.apache.tika.utils.XMLReaderUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.xml.sax.Attributes;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import iped.io.IStreamSource;
import iped.parsers.html.StreamingHtmlParser;
import iped.parsers.standard.RawStringParser;
import iped.parsers.util.Util;

/**
 * Custom parser of XML files. It uses a parser less strict than the default one
 * of Tika and also runs the strings parser, to index elements and attributes.
 * The Dublin Core elements are read as metadata, and so is the first title
 * element of a file that has no Dublin Core title.
 * 
 * @author Nassif
 *
 */
@TikaComponent(name = "iped-xml-parser", spi = false)
public class XMLParser extends DcXMLParser {

    private static final long serialVersionUID = 1L;
    private static final Logger LOGGER = LoggerFactory.getLogger(XMLParser.class);

    /**
     * Maximum number of Dublin Core elements read from a file. Files with many
     * records, like OAI-PMH lists and feeds, would put all their values in the
     * metadata of a single item.
     */
    static final int MAX_DUBLIN_CORE_ELEMENTS = 1000;

    private static class LimitReachedException extends SAXException {
        private static final long serialVersionUID = 1L;
    }
    private StreamingHtmlParser htmlParser = new StreamingHtmlParser();
    private RawStringParser rawParser = new RawStringParser();

    @Override
    public void parse(TikaInputStream stream, ContentHandler handler, Metadata metadata, ParseContext context)
            throws IOException, SAXException, TikaException {

        IStreamSource streamSource = context.get(IStreamSource.class);
        Path path = null;
        if (stream.hasFile() || streamSource == null) {
            path = stream.getPath();
        }

        context.set(HtmlMapper.class, IdentityHtmlMapper.INSTANCE);
        ContentHandler xmlHandler = this.getContentHandler(handler, metadata, context);
        // the elements of an XML file are not the head of an HTML page
        JsoupFilter htmlFilter = context.get(JsoupFilter.class);
        context.set(JsoupFilter.class, null);
        try {
            htmlParser.parse(stream, xmlHandler, metadata, context);
        } finally {
            context.set(JsoupFilter.class, htmlFilter);
        }

        if (path != null) {
            try (TikaInputStream is = TikaInputStream.get(path)) {
                parseDublinCore(is, metadata, context);
            }
            try (TikaInputStream is = TikaInputStream.get(path)) {
                rawParser.parse(is, handler, metadata, context);
            }
        } else {
            try (InputStream is = streamSource.getSeekableInputStream()) {
                parseDublinCore(is, metadata, context);
            }
            try (InputStream is = streamSource.getSeekableInputStream()) {
                Util.parse(rawParser, is, handler, metadata, context);
            }
        }

    }

    /**
     * Reads the Dublin Core elements with a namespace aware XML parser: the HTML
     * parser used for the text does not keep the namespaces, so the handlers of
     * {@link DcXMLParser} never match its events. A malformed file keeps the
     * elements read before the error, and the reading stops after
     * {@link #MAX_DUBLIN_CORE_ELEMENTS} elements.
     * <p>
     * A file without a Dublin Core title gets the text of its first element named
     * "title" without a prefix, which the HTML parser only sees in the head of a
     * page.
     */
    private void parseDublinCore(InputStream is, Metadata metadata, ParseContext context) {
        Metadata dublinCore = new Metadata();
        MetadataHandler handler = new MetadataHandler(getContentHandler(new DefaultHandler(), dublinCore, context));
        try {
            XMLReaderUtils.parseSAX(is, handler, context);
        } catch (LimitReachedException e) {
            LOGGER.debug("Limit of Dublin Core elements reached");
        } catch (IOException | SAXException | TikaException e) {
            LOGGER.debug("Error reading the Dublin Core elements: {}", e.toString());
        }
        for (String name : dublinCore.names()) {
            List<String> current = Arrays.asList(metadata.getValues(name));
            for (String value : dublinCore.getValues(name)) {
                // the HTML parser may already have set it, like the title
                if (!value.isBlank() && !current.contains(value)) {
                    metadata.add(name, value);
                }
            }
        }
        // the HTML parser writes an empty title when it finds none
        String[] titles = metadata.getValues(TikaCoreProperties.TITLE);
        metadata.remove(TikaCoreProperties.TITLE.getName());
        for (String title : titles) {
            if (!title.isBlank()) {
                metadata.add(TikaCoreProperties.TITLE, title);
            }
        }
        if (metadata.get(TikaCoreProperties.TITLE) == null && handler.title != null) {
            metadata.set(TikaCoreProperties.TITLE, handler.title);
        }
    }

    /**
     * Counts the Dublin Core elements and keeps the text of the first element named
     * "title" that has no prefix and some text.
     */
    private static class MetadataHandler extends ContentHandlerDecorator {

        // limit of the text kept as the title
        private static final int MAX_TITLE_LENGTH = 1000;

        private int dublinCoreElements;
        private int depth;
        // depth of the title element being read, or 0 outside of one
        private int titleDepth;
        private final StringBuilder text = new StringBuilder();
        private String title;

        MetadataHandler(ContentHandler handler) {
            super(handler);
        }

        @Override
        public void startElement(String uri, String localName, String name, Attributes atts) throws SAXException {
            super.startElement(uri, localName, name, atts);
            depth++;
            if (title == null && titleDepth == 0 && "title".equalsIgnoreCase(localName) && !name.contains(":")
                    && !DublinCore.NAMESPACE_URI_DC.equals(uri)) {
                titleDepth = depth;
                text.setLength(0);
            }
        }

        @Override
        public void characters(char[] ch, int start, int length) throws SAXException {
            super.characters(ch, start, length);
            if (titleDepth > 0 && text.length() < MAX_TITLE_LENGTH) {
                text.append(ch, start, Math.min(length, MAX_TITLE_LENGTH - text.length()));
            }
        }

        @Override
        public void endElement(String uri, String localName, String name) throws SAXException {
            super.endElement(uri, localName, name);
            if (depth == titleDepth) {
                titleDepth = 0;
                if (!text.toString().isBlank()) {
                    title = text.toString().strip().replaceAll("\\s+", " ");
                }
            }
            depth--;
            if (DublinCore.NAMESPACE_URI_DC.equals(uri) && ++dublinCoreElements >= MAX_DUBLIN_CORE_ELEMENTS) {
                throw new LimitReachedException();
            }
        }
    }

}
