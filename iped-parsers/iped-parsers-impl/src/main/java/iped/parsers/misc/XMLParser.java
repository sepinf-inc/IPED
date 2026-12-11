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
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.html.HtmlMapper;
import org.apache.tika.parser.html.JsoupFilter;
import org.apache.tika.parser.html.IdentityHtmlMapper;
import org.apache.tika.parser.xml.DcXMLParser;
import org.apache.tika.sax.ContentHandlerDecorator;
import org.apache.tika.utils.XMLReaderUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
 * The Dublin Core elements are read as metadata.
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
     */
    private void parseDublinCore(InputStream is, Metadata metadata, ParseContext context) {
        Metadata dublinCore = new Metadata();
        try {
            ContentHandler handler = getContentHandler(new DefaultHandler(), dublinCore, context);
            XMLReaderUtils.parseSAX(is, new ContentHandlerDecorator(handler) {
                private int elements;

                @Override
                public void endElement(String uri, String localName, String name) throws SAXException {
                    super.endElement(uri, localName, name);
                    if (DublinCore.NAMESPACE_URI_DC.equals(uri) && ++elements >= MAX_DUBLIN_CORE_ELEMENTS) {
                        throw new LimitReachedException();
                    }
                }
            }, context);
        } catch (LimitReachedException e) {
            LOGGER.debug("Limit of Dublin Core elements reached");
        } catch (IOException | SAXException | TikaException e) {
            LOGGER.debug("Error reading the Dublin Core elements: {}", e.toString());
        }
        for (String name : dublinCore.names()) {
            List<String> current = Arrays.asList(metadata.getValues(name));
            for (String value : dublinCore.getValues(name)) {
                // the HTML parser may already have set it, like the title
                if (!current.contains(value)) {
                    metadata.add(name, value);
                }
            }
        }
    }

}
