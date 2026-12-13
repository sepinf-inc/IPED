package iped.engine.graph;

import java.io.File;
import java.io.IOException;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Queries to the graph database of a case. Nodes and relationships are
 * identified by the id the database gives them, see {@link GraphNode#getId()}.
 */
public interface GraphService {

    /**
     * Opens the graph database.
     *
     * @param dbDir
     *            folder of the database
     * @param readOnly
     *            if no change is allowed, as when the graph is only analysed
     */
    void start(File dbDir, boolean readOnly) throws IOException;

    void stop() throws IOException;

    File getDbDir();

    void getEdges(String[] ids, EdgeQueryListener listener);

    void getNodes(Collection<String> ids, NodeQueryListener listener);

    void getNeighbours(String id, NodeEdgeQueryListener listener, int maxNodes);

    void getConnections(Set<String> ids, EdgeQueryListener listener);

    void getPaths(String source, String target, int maxDistance, PathQueryListener listener);

    void search(String param, NodeQueryListener listener);

    void findConnections(String id, ConnectionQueryListener listener);

    void findRelationships(String id, ConnectionQueryListener listener);

    void getNeighboursWithLabels(Collection<String> labels, String nodeId, NodeEdgeQueryListener listener,
            int maxNodes);

    void getNeighboursWithRelationships(Collection<String> relationships, String nodeId,
            NodeEdgeQueryListener listener, int maxNodes);

    List<GraphNode> search(String label, Map<String, Object> params);

    void search(String label, Map<String, Object> params, NodeQueryListener listener, String... ordering);

    void findLabels(LabelQueryListener listener);

    void findLinks(ExportLinksQuery query, LinkQueryListener listener);

    /**
     * Runs a query that returns paths in a column named "path".
     */
    void searchPaths(String query, Map<String, Object> params, PathQueryListener listener);

    /**
     * Runs a query typed by the user, which can only read the graph. Nodes,
     * relationships and paths are returned as {@link GraphNode},
     * {@link GraphRelationship} and {@link GraphPath}.
     *
     * @throws GraphQueryException
     *             if the query is not valid or fails
     */
    void advancedSearch(String string, FreeQueryListener listener);

    void getRelationships(Collection<String> ids, EdgeQueryListener listener);

    List<String> getMoreConnectedNodes(int maxNodes);

    int deleteRelationshipsFromDatasource(String evidenceUUID);

}
