package iped.app.graph;

import java.awt.Cursor;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.util.Iterator;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;

import javax.swing.JOptionPane;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.app.ui.Messages;
import iped.engine.graph.ExportLinksQuery;
import iped.engine.graph.GraphNode;
import iped.engine.graph.GraphService;
import iped.engine.graph.GraphServiceFactoryImpl;
import iped.engine.graph.LinkQueryListener;
import iped.viewers.api.CancelableWorker;
import iped.viewers.util.ProgressDialog;

public class ExportLinksWorker extends CancelableWorker<Void, Void> implements LinkQueryListener {

    private static Logger LOGGER = LoggerFactory.getLogger(ExportLinksWorker.class);

    private GraphModel model;
    private ExportLinksDialog dialog;
    private File output;
    private ExportLinksQuery query;

    private Writer out;
    private ProgressDialog progress;
    private long links;

    public ExportLinksWorker(GraphModel model, ExportLinksDialog dialog, File output, ExportLinksQuery query) {
        super();
        this.model = model;
        this.dialog = dialog;
        this.output = output;
        this.query = query;
        // the search can find a huge number of links: it shows how many and can be cancelled
        this.progress = new ProgressDialog(dialog, this, true);
        progress.setNote(Messages.getString("GraphAnalysis.LinksSearching", 0));
    }

    @Override
    public void linkFound(GraphNode node1, GraphNode node2) {
        if (isCancelled()) {
            throw new CancellationException();
        }
        if (++links % 1000 == 0) {
            progress.setNote(Messages.getString("GraphAnalysis.LinksSearching", links));
        }
        try {

            writeNode(node1);
            out.write(",");
            writeNode(node2);

            out.write("\r\n");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void writeNode(GraphNode node) throws IOException {
        String[] fieldNames = model.getDefaultFieldNames(node);

        String type = model.getType(node);
        String field = null;
        String value = null;
        for (String fieldName : fieldNames) {
            if (value == null || value.isEmpty()) {
                Object property = node.getProperty(fieldName);
                if (property != null) {
                    value = property.toString();
                    field = fieldName;
                }
            }
        }
        if (value == null) {
            Iterator<String> keys = node.getPropertyKeys().iterator();
            if (keys.hasNext()) {
                field = keys.next();
                value = node.getProperty(field).toString();
            } else {
                field = "";
                value = "";
            }
        }
        out.write("\"");
        out.write(type);
        out.write("\"");
        out.write(",");
        out.write("\"");
        out.write(field);
        out.write("\"");
        out.write(",");
        out.write("\"");
        out.write(value);
        out.write("\"");

    }

    @Override
    public boolean doCancel(boolean mayInterrupt) {
        // the search stops at the next link: an interrupt would close the files of the graph database
        return super.doCancel(false);
    }

    @Override
    protected Void doInBackground() throws Exception {
        dialog.setCursor(Cursor.getPredefinedCursor(Cursor.WAIT_CURSOR));
        dialog.setEnabled(false);
        // the destination is only replaced when all the links were written
        try (ExportFile file = new ExportFile(output)) {
            out = file.getWriter();
            writeHeader();
            GraphService graphService = GraphServiceFactoryImpl.getInstance().getGraphService();
            graphService.findLinks(query, this);
            if (isCancelled()) {
                throw new CancellationException();
            }
            file.commit();
        } finally {
            progress.close();
        }
        return null;
    }

    private void writeHeader() throws IOException {

        out.write(Messages.get("GraphAnalysis.Type"));
        out.write(",");
        out.write(Messages.get("GraphAnalysis.Property"));
        out.write(",");
        out.write(Messages.get("GraphAnalysis.Value"));
        out.write(",");
        out.write(Messages.get("GraphAnalysis.Type"));
        out.write(",");
        out.write(Messages.get("GraphAnalysis.Property"));
        out.write(",");
        out.write(Messages.get("GraphAnalysis.Value"));
        out.write("\r\n");

    }

    @Override
    protected void done() {
        dialog.setEnabled(true);
        dialog.setCursor(Cursor.getPredefinedCursor(Cursor.DEFAULT_CURSOR));
        if (isCancelled()) {
            return;
        }
        try {
            get();
        } catch (CancellationException e) {
            return;
        } catch (InterruptedException | ExecutionException e) {
            if (e.getCause() instanceof CancellationException) {
                return;
            }
            LOGGER.error("Error exporting links to " + output, e);
            JOptionPane.showMessageDialog(dialog, Messages.getString("GraphAnalysis.Error"), "Error",
                    JOptionPane.ERROR_MESSAGE);
            return;
        }
        dialog.showSucessMessage(output);
    }

}
