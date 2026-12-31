package iped.engine.webapi;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

import javax.ws.rs.GET;
import javax.ws.rs.POST;
import javax.ws.rs.Path;
import javax.ws.rs.PathParam;
import javax.ws.rs.Produces;
import javax.ws.rs.WebApplicationException;
import javax.ws.rs.core.MediaType;
import javax.ws.rs.core.Response;

import org.json.simple.JSONArray;
import org.json.simple.JSONObject;
import org.json.simple.JSONValue;
import org.json.simple.parser.ParseException;
import org.sleuthkit.datamodel.TskCoreException;

import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;
import io.swagger.annotations.ApiParam;
import iped.data.IIPEDSource;
import iped.data.IItem;
import iped.engine.config.Configuration;
import iped.engine.data.IPEDMultiSource;
import iped.engine.data.IPEDSource;
import iped.engine.data.ItemId;
import iped.engine.data.ItemIdSet;
import iped.engine.webapi.json.DataListJSON;
import iped.engine.webapi.json.DocIDJSON;
import iped.engine.webapi.json.SourceJSON;

@Api(value = "Sources")
@Path("sources")
public class Sources {
    private static final Logger LOGGER = Logger.getLogger(Sources.class.getName());

    public static IPEDMultiSource multiSource = null;
    public static Map<Integer, String> sourceIntToString;
    public static Map<String, Integer> sourceStringToInt;
    public static Map<String, String> sourcePathToStringID;

    public static void init(String urlToAskSources) throws IOException, ParseException {
        sourceIntToString = new HashMap<Integer, String>();
        sourceStringToInt = new HashMap<String, Integer>();
        sourcePathToStringID = new HashMap<String, String>();

        boolean confInited = false;
        List<IIPEDSource> sources = new ArrayList<IIPEDSource>();
        JSONArray arr = askSources(urlToAskSources);
        for (Object object : arr) {
            JSONObject jsonobj = (JSONObject) object;
            String id = (String) jsonobj.get("id");
            File file = new File((String) jsonobj.get("path"));

            sourcePathToStringID.put(file.toString(), id);

            if (!confInited) {
                Configuration.getInstance().loadConfigurables(file + File.separator + "iped", true); //$NON-NLS-1$
                confInited = true;
            }

            sources.add(openSource(file));
        }

        multiSource = new IPEDMultiSource(sources);
        // filling maps using path, to avoid relying on provided order
        for (int i = 0; i < multiSource.getAtomicSources().size(); i++) {
            IIPEDSource source = multiSource.getAtomicSourceBySourceId(i);
            String path = source.getCaseDir().toString();
            String id = sourcePathToStringID.get(path);
            if (sourceStringToInt.containsKey(id)) {
                throw new RuntimeException("duplicated id: " + id);
            }
            sourceStringToInt.put(id, i);
            sourceIntToString.put(i, id);
        }
    }

    public static IIPEDSource getSource(String sourceID) {
        Integer id = sourceStringToInt.get(sourceID);
        if (id == null) {
            // unknown sourceID -> 404 text/plain, same as in Search and Docs
            throw new WebApplicationException(Response.status(Response.Status.NOT_FOUND).type(MediaType.TEXT_PLAIN)
                    .entity("source not found: " + sourceID).build());
        }
        return multiSource.getAtomicSourceBySourceId(id);
    }

    /**
     * Returns the item ids, or throws a 404 WebApplicationException if a source
     * does not exist.
     */
    static ItemIdSet getItemIds(DocIDJSON[] docs) {
        ItemIdSet itemIds = new ItemIdSet();
        for (DocIDJSON d : docs) {
            itemIds.add(new ItemId(getSource(d.getSource()).getSourceId(), d.getId()));
        }
        return itemIds;
    }

    /**
     * Returns the Lucene id of a document, or throws a 404 WebApplicationException
     * if the source does not have a document with the given id.
     */
    static int getLuceneId(IIPEDSource source, int id) {
        int luceneId;
        try {
            luceneId = source.getLuceneId(id);
        } catch (IndexOutOfBoundsException e) {
            luceneId = -1;
        }
        // ids in the valid range but without a document are mapped to -1
        if (luceneId < 0) {
            throw new WebApplicationException(Response.status(Response.Status.NOT_FOUND).type(MediaType.TEXT_PLAIN)
                    .entity("document not found: " + id).build());
        }
        return luceneId;
    }

    /**
     * Returns an item, or throws a 404 WebApplicationException if it does not
     * exist.
     */
    static IItem getItem(IIPEDSource source, int id) {
        getLuceneId(source, id);
        return source.getItemByID(id);
    }

    private static IPEDSource openSource(File file) {
        IPEDSource source = new IPEDSource(file);
        // a dialog would block the requests until someone answers it in the server
        source.setAskDataSourcePathIfNotFound(false);
        return source;
    }

    /**
     * Checks if the content of an item can be read. It must be called before the
     * response starts, while the error can still be reported. Only the first byte is
     * read, so an error in the middle of the content is not detected here.
     *
     * @throws WebApplicationException
     *             404 if the content can not be read, e.g. if the evidence was moved
     */
    static void checkContent(IItem item) {
        Long length = item.getLength();
        if (length == null || length == 0) {
            return;
        }
        try (InputStream is = item.getBufferedInputStream()) {
            // the content of a missing file is empty
            if (is.read() != -1) {
                return;
            }
        } catch (IOException e) {
            LOGGER.log(Level.WARNING, "Error reading the content of document " + item.getId(), e);
        }
        throw new WebApplicationException(Response.status(Response.Status.NOT_FOUND).type(MediaType.TEXT_PLAIN)
                .entity("content not found: " + item.getId() + ", check if the evidence is accessible").build());
    }

    @ApiOperation(value = "List sources")
    @GET
    @Produces(MediaType.APPLICATION_JSON)
    public static DataListJSON<SourceJSON> listSources() throws TskCoreException, IOException {
        List<SourceJSON> data = new ArrayList<SourceJSON>();
        for (IIPEDSource source : multiSource.getAtomicSources()) {
            int id = source.getSourceId();
            String sourceID = sourceIntToString.get(id);
            data.add(getone(sourceID));
        }
        return new DataListJSON<SourceJSON>(data);
    }

    @ApiOperation(value = "Add source")
    @POST
    @Produces(MediaType.APPLICATION_JSON)
    public synchronized static Response addSource(@ApiParam(required = true) SourceJSON sourcejson) {
        String id = sourcejson.getId();
        String path = sourcejson.getPath();
        if (sourceStringToInt.containsKey(id)) {
            throw new RuntimeException("duplicated id: " + id);
        }
        sourcePathToStringID.put(path, id);

        List<IPEDSource> sources = multiSource.getAtomicSources();
        int last = sources.size();
        sources.add(openSource(new File(path)));
        if (last + 1 != sources.size()) {
            throw new RuntimeException("concurrency error adding source");
        }
        multiSource.init();
        IIPEDSource source = multiSource.getAtomicSourceBySourceId(last);
        String realpath = source.getCaseDir().toString();
        if (!path.equals(realpath)) {
            throw new RuntimeException("error adding source; expected " + path + " got " + realpath);
        }
        sourceStringToInt.put(id, last);
        sourceIntToString.put(last, id);

        return Response.ok().build();
    }

    @ApiOperation(value = "Get source's properties")
    @GET
    @Path("{sourceID}")
    @Produces(MediaType.APPLICATION_JSON)
    public static SourceJSON getone(@PathParam("sourceID") String sourceID) throws IOException, TskCoreException {
        SourceJSON result = new SourceJSON();
        IIPEDSource source = getSource(sourceID);
        result.setId(sourceID);
        result.setPath(source.getCaseDir().toString());
        return result;
    }

    private static JSONArray askSources(String urlToAskSources)
            throws MalformedURLException, IOException, ParseException {
        InputStream in;
        JSONArray result = new JSONArray();
        if ((new File(urlToAskSources)).exists()) {
            in = new FileInputStream(urlToAskSources);
        } else {
            URL url;
            try {
                url = URI.create(urlToAskSources).toURL();
            } catch (IllegalArgumentException e) {
                MalformedURLException ex = new MalformedURLException(
                        "Sources file not found and not a valid URL: " + urlToAskSources);
                ex.initCause(e);
                throw ex;
            }
            in = url.openConnection().getInputStream();
        }
        try {
            result = (JSONArray) JSONValue.parseWithException(new InputStreamReader(in, StandardCharsets.UTF_8));
        } finally {
            in.close();
        }
        return result;
    }
}
