package iped.geo.kml;

import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.function.Consumer;

import javax.swing.JProgressBar;
import javax.swing.SortOrder;

import org.apache.lucene.document.Document;
import org.apache.tika.metadata.Metadata;

import iped.data.IItemId;
import iped.geo.localization.Messages;
import iped.properties.BasicProps;
import iped.properties.ExtraProperties;
import iped.search.IIPEDSearcher;
import iped.search.IMultiSearchResult;
import iped.utils.DateUtil;
import iped.utils.SimpleHTMLEncoder;
import iped.viewers.api.IMultiSearchResultProvider;

public class GetResultsKMLWorker extends iped.viewers.api.CancelableWorker<KMLResult, Integer> {
    IMultiSearchResultProvider app;
    String[] colunas;
    JProgressBar progress;
    int contSemCoordenadas = 0, itemsWithGPS = 0;
    Consumer<KMLResult> consumer;

    public GetResultsKMLWorker(IMultiSearchResultProvider app, String[] colunas, JProgressBar progress, Consumer<KMLResult> consumer) {
        this.app = app;
        this.colunas = colunas;
        this.progress = progress;
        this.consumer = consumer;
    }

    @Override
    public void done() {
        if (consumer != null) {
            KMLResult kmlResult;
            try {
                kmlResult = this.get();
            } catch (Exception e) {
                e.printStackTrace();
                kmlResult = new KMLResult();
            }
            consumer.accept(kmlResult);
        }
    }

    @Override
    protected KMLResult doInBackground() throws Exception {
        KMLResult kmlResult = new KMLResult();
        try {
            StringBuilder tourPlayList = new StringBuilder("");
            StringBuilder kml = new StringBuilder("");

            String coluna = null;
            boolean descendingOrder = false;
            try {
                coluna = app.getSortColumn();
                descendingOrder = app.getSortOrder().equals(SortOrder.DESCENDING);
            } catch (Exception ex) {
                coluna = BasicProps.ID;
                descendingOrder = false;
            }

            kml.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>");
            kml.append("<kml xmlns=\"http://www.opengis.net/kml/2.2\" xmlns:gx=\"http://www.google.com/kml/ext/2.2\" >");
            kml.append("<Document>");
            kml.append("<name>" + Messages.getString("KMLResult.SearchResults") + "</name>");
            kml.append("<open>1</open>");
            kml.append("<description>" + Messages.getString("KMLResult.SearchResultsDescription") + "</description>");
            kml.append("<Style id=\"basico\"><BalloonStyle><![CDATA["
                    + " $[name] <br/> $[description] <br/> " + Messages.getString("KMLResult.ShowInTree")
                    + "]]>"
                    + "</BalloonStyle></Style>");

            kml.append("<Folder>");
            kml.append("<name>" + Messages.getString("KMLResult.Results") + "</name>");

            IMultiSearchResult results = app.getResults();
            Document doc;

            SimpleDateFormat df = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss");
            df.setTimeZone(TimeZone.getTimeZone("GMT"));

            if (progress != null) {
                progress.setMaximum(results.getLength());
            }

            String query = ExtraProperties.LOCATIONS.replace(":", "\\:") + ":*";

            IIPEDSearcher searcher = app.createNewSearch(query);
            IMultiSearchResult multiResult = searcher.multiSearch();

            Map<IItemId, List<Integer>> gpsItems = new HashMap<>();
            for (IItemId item : multiResult.getIterator()) {
                gpsItems.put(item, null);
            }

            for (int row = 0; row < results.getLength(); row++) {

                if (progress != null) {
                    progress.setValue(row + 1);
                }

                IItemId item = results.getItem(app.getResultsTable().convertRowIndexToModel(row));

                if (!gpsItems.containsKey(item)) {
                    continue;
                }

                int luceneId = app.getIPEDSource().getLuceneId(item);
                doc = app.getIPEDSource().storedFields().document(luceneId);

                String lat;
                String longit;
                String alt = resolveAltitude(doc);

                String[] locations = doc.getValues(ExtraProperties.LOCATIONS);

                if (locations != null && locations.length == 1) {
                    String[] locs = locations[0].split(";");
                    lat = locs[0].trim();
                    longit = locs[1].trim();
                    generateLocationKML(tourPlayList, kml, coluna, doc, df, row, item, lat, longit, alt, -1);
                    gpsItems.put(item, null);

                } else if (locations != null && locations.length > 1) {
                    int subitem = -1;
                    List<Integer> subitems = new ArrayList<>();
                    gpsItems.put(item, subitems);
                    for (String location : locations) {
                        String[] locs = location.split(";");
                        lat = locs[0].trim();
                        longit = locs[1].trim();
                        generateLocationKML(tourPlayList, kml, coluna, doc, df, row, item, lat, longit, alt, ++subitem);
                        subitems.add(subitem);
                    }
                } else {
                    contSemCoordenadas++;
                }

            }
            kml.append("</Folder>");

            kml.append("<gx:Tour>");
            if (descendingOrder) {
                kml.append("  <name>" + coluna + "-DESC</name>");
            } else {
                kml.append("  <name>" + coluna + "</name>");
            }
            kml.append("  <gx:Playlist>");
            kml.append(tourPlayList);
            kml.append("  </gx:Playlist>");
            kml.append("</gx:Tour>");

            kml.append("</Document>");
            kml.append("</kml>");

            kmlResult.setResultKML(kml.toString(), itemsWithGPS, gpsItems);

        } catch (Exception e) {
            e.printStackTrace();
        } finally {
            // Thread.currentThread().setContextClassLoader(oldCcl);

        }

        return kmlResult;

    }

    public static String getBaseGID(String gid) {
        if (gid.split("_").length == 4) {
            return gid.substring(0, gid.lastIndexOf('_'));
        } else
            return gid;

    }

    private void generateLocationKML(StringBuilder tourPlayList, StringBuilder outerKml, String coluna, org.apache.lucene.document.Document doc, SimpleDateFormat df, int row, IItemId item, String lat, String longit, String alt,
            int subitem) {
        if (progress != null)
            progress.setString(Messages.getString("KMLResult.LoadingGPSData") + ": " + (++itemsWithGPS));

        // necessário para múltiplos casos carregados, pois ids se repetem
        String gid;
        if (subitem < 0) {
            gid = "marker_" + item.getSourceId() + "_" + item.getId();
        } else {
            gid = "marker_" + item.getSourceId() + "_" + item.getId() + "_" + subitem;
        }

        StringBuilder kml = new StringBuilder();
        kml.append("<Placemark>");
        // kml+="<styleUrl>#basico</styleUrl>";
        kml.append("<id>" + gid + "</id>");
        kml.append("<name>" + htmlFormat(doc.get(BasicProps.NAME)) + "</name>");
        if (!BasicProps.ID.equals(coluna))
            kml.append("<description>" + htmlFormat(coluna) + ":" + htmlFormat(doc.get(coluna)) + "</description>");
        else
            kml.append("<description>" + htmlFormat(coluna) + ":" + htmlFormat(gid) + "</description>");

        if (alt == null) {
            kml.append("<Point><coordinates>" + longit + "," + lat + ",0</coordinates></Point>");
        } else {
            kml.append("<Point><altitudemode>absolute</altitudemode><extrude>1</extrude><coordinates>" + longit + ","
                    + lat + "," + alt + "</coordinates></Point>");
        }

        tourPlayList.append("<gx:FlyTo>"
                + "<gx:duration>5.0</gx:duration>"
                + "<gx:flyToMode>bounce</gx:flyToMode>"
                + "<LookAt>"
                + "<longitude>" + longit + "</longitude>"
                + "<latitude>" + lat + "</latitude>"
                + "<altitude>300</altitude>"
                + "<altitudeMode>relativeToGround</altitudeMode>"
                + "</LookAt>"
                + "</gx:FlyTo>"
                + "<gx:AnimatedUpdate><gx:duration>0.0</gx:duration><Update><targetHref/><Change>"
                + " <Placemark targetId=\"" + gid + "\"><gx:balloonVisibility>1</gx:balloonVisibility></Placemark>"
                + " </Change></Update></gx:AnimatedUpdate>"
                + "<gx:Wait><gx:duration>1.0</gx:duration></gx:Wait>"
                + "<gx:AnimatedUpdate><gx:duration>0.0</gx:duration><Update><targetHref/><Change>"
                + " <Placemark targetId=\"" + gid + "\"><gx:balloonVisibility>0</gx:balloonVisibility></Placemark>"
                + " </Change></Update></gx:AnimatedUpdate>");

        kml.append("<ExtendedData>");

        for (int j = 0; j < colunas.length; j++) {
            if (!BasicProps.ID.equals(colunas[j]))
                kml.append("<Data name=\"" + htmlFormat(colunas[j]) + "\"><value>" + htmlFormat(doc.get(colunas[j]))
                        + "</value></Data>");
            else
                kml.append("<Data name=\"" + BasicProps.ID + "\"><value>" + gid + "</value></Data>");
        }

        boolean checked = app.getIPEDSource().getMultiBookmarks().isChecked(item);
        kml.append("<Data name=\"checked\"><value>" + checked + "</value></Data>");

        boolean selected = app.getResultsTable().isRowSelected(row);
        kml.append("<Data name=\"selected\"><value>" + selected + "</value></Data>");
        kml.append("</ExtendedData>");

        String dataCriacao = doc.get(BasicProps.CREATED);
        if (dataCriacao != null && !dataCriacao.isEmpty())
            try {
                dataCriacao = df.format(DateUtil.stringToDate(dataCriacao)) + "Z";
            } catch (ParseException e) {
                dataCriacao = "";
            }
        kml.append("<TimeSpan><begin>" + dataCriacao + "</begin></TimeSpan>");

        kml.append("</Placemark>");

        outerKml.append(kml);
    }

    static public String htmlFormat(String html) {
        if (html == null) {
            return "";
        }
        return SimpleHTMLEncoder.htmlEncode(html);
    }

    static public String resolveAltitude(Document doc) {
        String alt = doc.get(ExtraProperties.COMMON_META_PREFIX + Metadata.ALTITUDE.getName());
        return alt;
    }
}
