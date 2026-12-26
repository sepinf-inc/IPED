package iped.app.graph;

import java.util.Collection;
import java.util.HashSet;

import javax.swing.SwingWorker;

import org.kharon.Node;

import iped.app.ui.Messages;
import iped.engine.graph.GraphNode;
import iped.engine.graph.GraphService;
import iped.engine.graph.GraphServiceFactoryImpl;
import iped.engine.graph.NodeQueryListener;

class AddNodeWorker extends SwingWorker<Void, Node> implements NodeQueryListener {

    private final AppGraphAnalytics app;

    private Collection<String> ids;
    private Collection<String> added = new HashSet<>();
    private Collection<Node> nodes = new HashSet<>();
    private int found = 0;

    public AddNodeWorker(AppGraphAnalytics appGraphAnalytics, Collection<String> ids) {
        super();
        app = appGraphAnalytics;
        this.ids = ids;
    }

    public Collection<Node> getAddedNodes() {
        return nodes;
    }

    @Override
    public boolean nodeFound(GraphNode graphNode) {
        found++;
        app.increaseProgress((int) ((found / this.ids.size()) * 100));
        Node node = this.app.addNode(graphNode);
        if (node != null) {
            this.added.add(graphNode.getId());
            this.nodes.add(node);

        }
        return true;
    }

    @Override
    protected Void doInBackground() throws Exception {
        app.setStatus(Messages.getString("GraphAnalysis.Processing"));
        app.setProgress(0);
        GraphService graphService = GraphServiceFactoryImpl.getInstance().getGraphService();
        graphService.getNodes(ids, this);
        return null;
    }

    @Override
    protected void done() {
        app.setStatus(Messages.getString("GraphAnalysis.Done"));
        app.setProgress(100);
        app.graphPane.selectNodes(added);
    }

}