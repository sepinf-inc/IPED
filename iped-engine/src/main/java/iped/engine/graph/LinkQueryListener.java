package iped.engine.graph;

public interface LinkQueryListener {

    /**
     * @throws java.util.concurrent.CancellationException
     *             to stop the search
     */
    void linkFound(GraphNode node1, GraphNode node2);

}
