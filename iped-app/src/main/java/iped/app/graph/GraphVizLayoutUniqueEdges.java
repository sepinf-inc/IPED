package iped.app.graph;

import java.awt.FontMetrics;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.kharon.Edge;
import org.kharon.Graph;
import org.kharon.Node;
import org.kharon.layout.AbstractHistoryEnabledLayout.LayoutAction;
import org.kharon.layout.graphviz.GraphVizAlgorithm;
import org.kharon.layout.graphviz.GraphVizLayout;
import org.kharon.layout.graphviz.GraphVizResolver;

public class GraphVizLayoutUniqueEdges extends GraphVizLayout {

    public GraphVizLayoutUniqueEdges(GraphVizAlgorithm algorithm, GraphVizResolver graphVizResolver) {
        super(algorithm, graphVizResolver);
    }

    /**
     * Gives GraphViz a copy of the graph where the nodes have other ids. The ids
     * are written as they are in the DOT language, where one like "#12:345", from
     * the graph database, is not valid: GraphViz takes the '#' as the start of a
     * comment and waits forever for the end of the graph.
     */
    @Override
    protected void performLayout(Graph graph, LayoutAction action, FontMetrics fontMetrics) {
        Graph aliasGraph = new Graph();
        Map<String, String> aliases = new HashMap<>();
        Map<String, Node> nodesByAlias = new HashMap<>();
        for (Node node : graph.getNodes()) {
            String alias = "n" + aliases.size();
            aliases.put(node.getId(), alias);
            nodesByAlias.put(alias, node);
            Node aliasNode = new Node(alias, node.getX(), node.getY());
            aliasNode.setSize(node.getSize());
            aliasGraph.addNode(aliasNode);
        }
        // one edge for each pair of nodes is enough for the layout
        Set<String> pairs = new HashSet<>();
        for (Edge edge : graph.getEdges()) {
            String source = aliases.get(edge.getSource());
            String target = aliases.get(edge.getTarget());
            if (source != null && target != null && pairs.add(source + "-" + target)) {
                aliasGraph.addEdge(new Edge("e" + pairs.size(), source, target));
            }
        }
        super.performLayout(aliasGraph, new LayoutAction() {
            @Override
            public void move(Node aliasNode, int oldX, int oldY, int x, int y) {
                aliasNode.setX(x);
                aliasNode.setY(y);
                action.move(nodesByAlias.get(aliasNode.getId()), oldX, oldY, x, y);
            }
        }, fontMetrics);
    }

    @Override
    public List<Graph> getConnectedSubGraphs(Graph graph) {
        List<Graph> subGraphs = new ArrayList<>();

        if (!graph.isEmpty()) {
            Set<Node> processed = new HashSet<>();
            Set<Node> nodes = graph.getNodes();

            Iterator<Node> iterator = nodes.iterator();
            while (iterator.hasNext()) {
                Node start = iterator.next();

                if (!processed.contains(start)) {
                    Graph subGraph = new Graph();
                    visit(start, processed, subGraph, graph);
                    subGraphs.add(subGraph);
                }
            }
        }
        return subGraphs;
    }

    private void visit(Node start, Set<Node> control, Graph subGraph, Graph graph) {
        control.add(start);

        subGraph.addNode(start);

        Set<Node> neighbours = graph.getNeighbours(start);
        for (Node neighbour : neighbours) {
            if (!control.contains(neighbour)) {
                visit(neighbour, control, subGraph, graph);
            }
        }

        Collection<Edge> edges = graph.getEdges(start);
        HashMap<String, Edge> overlappedEdges = new HashMap<>();
        for (Edge edge : edges) {
            overlappedEdges.putIfAbsent(edge.getSource() + "-" + edge.getTarget(), edge);
        }
        subGraph.addEdges(overlappedEdges.values());
    }
}
