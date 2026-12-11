/*
 * Copyright 2015-2015, Wladimir Leite
 * 
 * This file is part of Indexador e Processador de Evidencias Digitais (IPED).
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
package iped.parsers.ares;

import java.io.IOException;
import java.io.InputStream;
import java.text.DateFormat;
import java.text.DecimalFormat;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TimeZone;

import org.apache.tika.config.Field;
import org.apache.tika.exception.TikaException;
import org.apache.tika.metadata.HttpHeaders;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.AbstractParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.XHTMLContentHandler;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.AttributesImpl;

import iped.data.IItemReader;
import iped.parsers.util.BeanMetadataExtraction;
import iped.parsers.util.ChildPornHashLookup;
import iped.parsers.util.Messages;
import iped.parsers.util.P2PUtil;
import iped.properties.ExtraProperties;
import iped.search.IItemSearcher;
import iped.utils.LocalizedFormat;

/**
 * Parser for Ares Galaxy ShareH.dat e ShareL.dat files.
 * 
 * @author Wladimir
 */
public class AresParser extends AbstractParser {
    private static final long serialVersionUID = -8593145271649456168L;

    private static final Set<MediaType> SUPPORTED_TYPES = Collections.singleton(MediaType.application("x-ares-galaxy"));
    public static final String ARES_MIME_TYPE = "application/x-ares-galaxy";
    public static final String ARES_ENTRY_MIME_TYPE = "application/x-ares-galaxy-entry";
    public static final String[] header = new String[] { Messages.getString("AresParser.Seq"),
            Messages.getString("AresParser.Title"), Messages.getString("AresParser.Path"),
            Messages.getString("AresParser.HashSha1"), Messages.getString("AresParser.FileDate"),
            Messages.getString("AresParser.Size"), Messages.getString("AresParser.Shared"),
            Messages.getString("AresParser.Corrupted"), Messages.getString("AresParser.Artist"),
            Messages.getString("AresParser.Album"), Messages.getString("AresParser.Category"),
            Messages.getString("AresParser.URL"), Messages.getString("AresParser.Comments"),
            Messages.getString("AresParser.FoundInPedoHashDB"), Messages.getString("AresParser.FoundInCase")};

    public static final String strYes = Messages.getString("AresParser.Yes");
    public static final String strNo = Messages.getString("AresParser.No");

    private boolean extractEntries = false;

    @Field
    public void setExtractEntries(boolean value) {
        this.extractEntries = value;
    }

    @Override
    public Set<MediaType> getSupportedTypes(ParseContext context) {
        return SUPPORTED_TYPES;
    }

    @Override
    public void parse(InputStream stream, ContentHandler handler, Metadata metadata, ParseContext context)
            throws IOException, SAXException, TikaException {
        final DecimalFormat nf = LocalizedFormat.getDecimalInstance("#,##0");
        final DateFormat df = new SimpleDateFormat(Messages.getString("AresParser.DateFormat"));
        df.setTimeZone(TimeZone.getTimeZone("GMT+0"));

        BeanMetadataExtraction bme = null;

        if (extractEntries) {
            bme = new BeanMetadataExtraction(ExtraProperties.P2P_META_PREFIX, ARES_ENTRY_MIME_TYPE);
            bme.setNameProperty("title");
            // normalization to use same property name of other p2p parsers
            bme.registerPropertyNameMapping(AresEntry.class, "title", "name");
            bme.registerPropertyNameMapping(AresEntry.class, "hash", "sha1");
            bme.registerTransformationMapping(AresEntry.class, ExtraProperties.LINKED_ITEMS, "sha-1:${hash}");
            bme.registerTransformationMapping(AresEntry.class, ExtraProperties.SHARED_HASHES, "${shared ? hash : null}");
            bme.registerTransformationMapping(AresEntry.class, "title", "Share-Entry-[${title}].dat");
            bme.setLocalTime(true);
        }

        metadata.set(HttpHeaders.CONTENT_TYPE, ARES_MIME_TYPE);
        metadata.remove(TikaCoreProperties.RESOURCE_NAME_KEY);

        List<AresEntry> l = iped.parsers.ares.AresDecoder.parseToList(stream);
        if (l == null)
            return;
        metadata.set(ExtraProperties.P2P_REGISTRY_COUNT, String.valueOf(l.size()));
        if (l.isEmpty())
            return;

        IItemSearcher searcher = context.get(IItemSearcher.class);

        XHTMLContentHandler xhtml = new XHTMLContentHandler(handler, metadata);
        xhtml.startDocument();

        xhtml.startElement("style");
        xhtml.characters(
                ".dt { border-collapse: collapse; font-family: Arial, sans-serif; width: 2400px; margin-right: 32px; margin-bottom: 32px; } "
                        + ".rh { font-weight: bold; text-align: center; background-color:#AAAAEE; } "
                        + ".ra { vertical-align: middle; } "
                        + ".rb { background-color:#E7E7F0; vertical-align: middle; } "
                        + ".rr { background-color:#E77770; vertical-align: middle; } "
                        + ".s { border: solid; border-width: thin; padding: 3px; text-align: center; vertical-align: middle; word-wrap: break-word; width: 80px; } "
                        + ".e { border: solid; border-width: thin; padding: 3px; text-align: center; vertical-align: middle; word-wrap: break-word; width: 150px; font-family: monospace; } "
                        + ".a { border: solid; border-width: thin; padding: 3px; text-align: center; vertical-align: middle; word-wrap: break-word; width: 110px; } "
                        + ".b { border: solid; border-width: thin; padding: 3px; text-align: left; vertical-align: middle; word-wrap: break-word; word-break: break-all; width: 450px; } "
                        + ".z { border: solid; border-width: thin; padding: 3px; text-align: left; vertical-align: middle; word-wrap: break-word; word-break: break-all; width: 160px; } "
                        + ".c { border: solid; border-width: thin; padding: 3px; text-align: right; vertical-align: middle; word-wrap: break-word;  width: 110px; } ");
        xhtml.endElement("style");
        xhtml.newline();

        xhtml.startElement("p");
        xhtml.characters(Messages.getString("P2P.FoundInPedoHashDB"));
        xhtml.endElement("p");
        xhtml.newline();

        xhtml.startElement("table", "class", "dt");
        int cont = 1;
        List<String> cells = new ArrayList<String>();

        boolean[] present = new boolean[header.length];
        present[0] = present[6] = present[7]  = present[13]  = present[14] =  true;
        for (int i = 1; i < header.length; i++) {
            boolean found = false;
            for (AresEntry e : l) {
                if (i == 1 && isUsed(e.getTitle()))
                    found = true;
                if (i == 2 && isUsed(e.getPath()))
                    found = true;
                if (i == 3 && isUsed(e.getHash()))
                    found = true;
                if (i == 4 && e.getDate() != null)
                    found = true;
                if (i == 5 && e.getFileSize() != 0)
                    found = true;
                if (i == 8 && isUsed(e.getArtist()))
                    found = true;
                if (i == 9 && isUsed(e.getAlbum()))
                    found = true;
                if (i == 10 && isUsed(e.getCategory()))
                    found = true;
                if (i == 11 && isUsed(e.getUrl()))
                    found = true;
                if (i == 12 && isUsed(e.getComment()))
                    found = true;
                if (found)
                    break;
            }
            if (found)
                present[i] = true;
        }

        int hashAlertHits = 0;
        String[] colClass = new String[header.length];
        Arrays.fill(colClass, "a");
        colClass[0] = "s";

        for (int i = -1; i < l.size(); i++) {
            cells.clear();
            String trClass = "";
            AresEntry e = null;
            if (i == -1) {
                for (int j = 0; j < header.length; j++) {
                    cells.add(header[j]);
                }
                trClass = "rh";
            } else {
                if (i % 2 == 0)
                    trClass = "ra";
                else
                    trClass = "rb";
                e = l.get(i);
                cells.add(String.valueOf(cont++));
                cells.add(e.getTitle());
                cells.add(e.getPath());
                String hash = e.getHash();
                if (e.isShared())
                    metadata.add(ExtraProperties.SHARED_HASHES, hash);
                List<String> hashSets = ChildPornHashLookup.lookupHash("sha-1", hash);
                if (!hashSets.isEmpty()) {
                    hashAlertHits++;
                    trClass = "rr";
                    e.setFoundInHashDB(hashSets.toString());
                }
                cells.add(hash.substring(0, hash.length() / 2) + " " + hash.substring(hash.length() / 2));
                cells.add(e.getDate() == null ? "-" : df.format(e.getDate()));
                cells.add(e.getFileSize() == 0 ? "-" : nf.format(e.getFileSize()));
                cells.add(e.isShared() ? strYes : strNo);
                cells.add(e.isCorrupted() ?  strYes : strNo);
                cells.add(e.getArtist());
                cells.add(e.getAlbum());
                cells.add(e.getCategory());
                cells.add(e.getUrl());
                cells.add(e.getComment());
                cells.add(!hashSets.isEmpty() ? hashSets.toString() : "");
                cells.add(" ");
                colClass[1] = colClass[2] = "b";
                colClass[3] = "e";
                colClass[5] = "c";
                Arrays.fill(colClass, 8, 13, "z");

                if (extractEntries) {
                    bme.extractEmbedded(i, context, metadata, handler, e);
                }
            }

            AttributesImpl attributes = new AttributesImpl();
            attributes.addAttribute("", "class", "class", "CDATA", trClass);
            if (e != null && e.getHash() != null && !e.getHash().isEmpty()) {
                attributes.addAttribute("", "name", "name", "CDATA", e.getHash().toUpperCase());
            }
            xhtml.startElement("tr", attributes);
            for (int j = 0; j < cells.size(); j++) {
                if (present[j]) {
                    xhtml.startElement("td", "class", colClass[j]);
                    if (i < 0 || i >= l.size())
                        xhtml.startElement("b");
                    String s = cells.get(j);
                    if (s == null || s.isEmpty())
                        s = " ";
                    if (j != 1 || e == null)
                        xhtml.characters(s);
                    else {
                        IItemReader item = P2PUtil.searchItemInCase(searcher, "sha-1", e.getHash());
                        if (item != null) {
                            P2PUtil.printNameWithLink(xhtml, item, s);
                            cells.set(cells.size() - 1, strYes);
                            e.setFoundInCase(true);
                        } else {
                            xhtml.characters(s);
                        }
                    }

                    if (i < 0 || i >= l.size())
                        xhtml.endElement("b");
                    xhtml.endElement("td");
                }
            }
            xhtml.endElement("tr");
            xhtml.newline();

        }

        if (hashAlertHits > 0)
            metadata.set(ExtraProperties.CSAM_HASH_HITS, Integer.toString(hashAlertHits));

        xhtml.endElement("table");
        xhtml.endDocument();
    }

    private boolean isUsed(String s) {
        return s != null && !s.isEmpty();
    }
}