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

import org.apache.tika.annotation.TikaComponent;
import org.apache.tika.exception.TikaException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.html.HtmlMapper;
import org.apache.tika.parser.html.JSoupParser;
import org.apache.tika.parser.html.IdentityHtmlMapper;
import org.apache.tika.parser.xml.DcXMLParser;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import iped.io.IStreamSource;
import iped.parsers.standard.RawStringParser;
import iped.parsers.util.Util;

/**
 * Parser customizado para arquivos XML. Usa um parser menos restrito que o
 * parser padrão do Tika e tb executa o parser de strings para indexar elementos
 * e atributos.
 * 
 * @author Nassif
 *
 */
@TikaComponent(name = "iped-xml-parser", spi = false)
public class XMLParser extends DcXMLParser {

    private static final long serialVersionUID = 1L;
    private JSoupParser htmlParser = new JSoupParser();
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
        htmlParser.parse(stream, xmlHandler, metadata, context);

        if (path != null) {
            try (TikaInputStream is = TikaInputStream.get(path)) {
                rawParser.parse(is, handler, metadata, context);
            }
        } else {
            try (InputStream is = streamSource.getSeekableInputStream()) {
                Util.parse(rawParser, is, handler, metadata, context);
            }
        }

    }

}
