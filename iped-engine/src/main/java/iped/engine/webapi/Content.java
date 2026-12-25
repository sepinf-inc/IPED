package iped.engine.webapi;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URISyntaxException;

import javax.ws.rs.GET;
import javax.ws.rs.Path;
import javax.ws.rs.PathParam;
import javax.ws.rs.Produces;
import javax.ws.rs.WebApplicationException;
import javax.ws.rs.core.MediaType;
import javax.ws.rs.core.Response;
import javax.ws.rs.core.StreamingOutput;

import org.apache.commons.io.IOUtils;
import org.sleuthkit.datamodel.TskCoreException;

import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;
import io.swagger.annotations.ApiResponse;
import io.swagger.annotations.ApiResponses;
import iped.data.IIPEDSource;
import iped.data.IItem;

@Api(value = "Documents")
@Path("sources/{sourceID}/docs/{id}/content")
public class Content {

    @ApiOperation(value = "Get document's raw content")
    @ApiResponses({ @ApiResponse(code = 404, message = "source, document or its content not found") })
    @GET
    @Produces(MediaType.APPLICATION_OCTET_STREAM)
    public Response content(@PathParam("sourceID") String sourceID, @PathParam("id") int id)
            throws TskCoreException, IOException, URISyntaxException {

        IIPEDSource source = Sources.getSource(sourceID);
        return getResponse(Sources.getItem(source, id));
    }

    static Response getResponse(final IItem item) {
        org.apache.tika.mime.MediaType itemMediaType = item.getMediaType();
        String contentType = (itemMediaType != null && !itemMediaType.toString().isEmpty()) ? itemMediaType.toString()
                : MediaType.APPLICATION_OCTET_STREAM;
        Sources.checkContent(item);
        return Response.status(200).type(contentType).header("Content-Length", item.getLength())
                .header("Content-Disposition", "attachment; filename=\"" + item.getName() + "\"")
                .entity(new StreamingOutput() {
                    @Override
                    public void write(OutputStream arg0) throws IOException, WebApplicationException {
                        try (InputStream is = item.getBufferedInputStream()) {
                            IOUtils.copy(is, arg0);
                        }
                    }
                }).build();
    }
}
