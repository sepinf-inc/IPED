package iped.engine.graph;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.arcadedb.database.Database;
import com.arcadedb.database.DatabaseFactory;
import com.arcadedb.database.DatabaseInternal;
import com.arcadedb.database.Document;
import com.arcadedb.database.RID;
import com.arcadedb.engine.ComponentFile;
import com.arcadedb.exception.QueryNotIdempotentException;
import com.arcadedb.graph.Edge;
import com.arcadedb.graph.Vertex;
import com.arcadedb.query.opencypher.Labels;
import com.arcadedb.query.opencypher.query.OpenCypherQueryEngine;
import com.arcadedb.query.opencypher.traversal.TraversalPath;
import com.arcadedb.query.sql.executor.Result;
import com.arcadedb.query.sql.executor.ResultSet;

/**
 * Graph queries over an embedded ArcadeDB database, using its openCypher
 * engine.
 */
public class GraphServiceImpl implements GraphService {

    private static Logger LOGGER = LoggerFactory.getLogger(GraphServiceImpl.class);

    private static final String CYPHER = "opencypher";

    private DatabaseFactory factory;
    private Database database;
    private boolean started = false;
    private File dbDir;

    /**
     * Receives the rows of a query, with the values already converted by
     * {@link Converter#toIped(Object)}.
     */
    private interface RowListener {

        /**
         * @return false to stop reading the result
         */
        boolean rowFound(Map<String, Object> row);
    }

    @Override
    public synchronized void start(File dbDir, boolean readOnly) {
        if (!started) {
            LOGGER.info("Opening graph database at {}{}", dbDir.getAbsolutePath(), readOnly ? " (read only)" : "");
            factory = GraphDatabase.getFactory(dbDir);
            database = factory.open(readOnly ? ComponentFile.MODE.READ_ONLY : ComponentFile.MODE.READ_WRITE);
            this.dbDir = dbDir;
            started = true;
        } else {
            LOGGER.info("Graph database already open.");
        }
    }

    @Override
    public synchronized void stop() {
        if (started) {
            LOGGER.info("Closing graph database.");
            try {
                database.close();
            } finally {
                factory.close();
                started = false;
            }
        } else {
            LOGGER.info("Graph database already closed.");
        }
    }

    Database getDatabase() {
        return database;
    }

    @Override
    public synchronized File getDbDir() {
        return dbDir;
    }

    /**
     * Runs a read only query and gives its rows to the listener, as values that
     * can be used after the query has finished.
     */
    private void query(String query, Map<String, Object> params, RowListener listener) {
        try (ResultSet result = database.query(CYPHER, query, params)) {
            read(result, listener);
        }
    }

    private void read(ResultSet result, RowListener listener) {
        Converter converter = new Converter();
        boolean proceed = true;
        while (proceed && result.hasNext()) {
            proceed = listener.rowFound(converter.toRow(result.next()));
        }
    }

    /**
     * Converts the values of the result of one query to values that can be used
     * after it has finished. A node is not read again while it is being returned,
     * like the node shared by the relationships of a neighbourhood: reading it
     * takes a time proportional to its number of relationships.
     */
    private static class Converter {

        /** Nodes kept to be used again, so the memory used does not grow with the size of the result. */
        private static final int MAX_CACHED_NODES = 10000;

        // most recently used nodes
        private final Map<String, GraphNode> nodes = new LinkedHashMap<>(16, 0.75f, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Entry<String, GraphNode> eldest) {
                return size() > MAX_CACHED_NODES;
            }
        };

        Map<String, Object> toRow(Result result) {
            Map<String, Object> row = new LinkedHashMap<>();
            for (String column : result.getPropertyNames()) {
                row.put(column, toIped((Object) result.getProperty(column)));
            }
            return row;
        }

        /**
         * Converts the nodes, relationships and paths, also inside lists and maps,
         * to the detached types of IPED. Other values are returned as they are.
         */
        Object toIped(Object value) {
            if (value instanceof Vertex) {
                return toIped((Vertex) value);
            }
            if (value instanceof Edge) {
                return toIped((Edge) value);
            }
            if (value instanceof TraversalPath) {
                TraversalPath path = (TraversalPath) value;
                List<GraphNode> pathNodes = new ArrayList<>();
                for (Vertex vertex : path.getVertices()) {
                    pathNodes.add(toIped(vertex));
                }
                List<GraphRelationship> relationships = new ArrayList<>();
                for (Edge edge : path.getEdges()) {
                    relationships.add(toIped(edge));
                }
                return new GraphPath(pathNodes, relationships);
            }
            if (value instanceof Result) {
                Result result = (Result) value;
                if (result.isElement()) {
                    return toIped(result.toElement());
                }
                return toIped(result.toMap());
            }
            if (value instanceof Document) {
                return toIped(((Document) value).propertiesAsMap());
            }
            if (value instanceof Map) {
                Map<Object, Object> map = new LinkedHashMap<>();
                for (Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
                    map.put(entry.getKey(), toIped(entry.getValue()));
                }
                return map;
            }
            if (value instanceof Collection) {
                List<Object> list = new ArrayList<>();
                for (Object item : (Collection<?>) value) {
                    list.add(toIped(item));
                }
                return list;
            }
            return value;
        }

        GraphNode toIped(Vertex vertex) {
            return nodes.computeIfAbsent(vertex.getIdentity().toString(),
                    id -> new GraphNode(id, Labels.getLabels(vertex), vertex.propertiesAsMap(), getDegree(vertex)));
        }

        /**
         * @return the number of relationships of the node, where a relationship from
         *         the node to itself counts once
         */
        private static int getDegree(Vertex vertex) {
            long degree = vertex.countEdges(Vertex.DIRECTION.BOTH);
            if (degree > 0) {
                RID id = vertex.getIdentity();
                for (RID neighbour : vertex.getConnectedVertexRIDs(Vertex.DIRECTION.OUT)) {
                    if (id.equals(neighbour)) {
                        degree--;
                    }
                }
            }
            return (int) degree;
        }

        private GraphRelationship toIped(Edge edge) {
            return new GraphRelationship(edge.getIdentity().toString(), edge.getTypeName(),
                    toIped(edge.getOutVertex()), toIped(edge.getInVertex()), edge.propertiesAsMap());
        }
    }

    @Override
    public List<String> getMoreConnectedNodes(int maxNodes) {
        List<String> ids = new ArrayList<>();
        query("MATCH (n) RETURN elementId(n) as id, COUNT { (n)--() } as degree ORDER BY degree DESC LIMIT "
                + maxNodes, Collections.emptyMap(), row -> {
                    if (((Number) row.get("degree")).longValue() > 0) {
                        ids.add((String) row.get("id"));
                    }
                    return true;
                });
        return ids;
    }

    @Override
    public void getEdges(String[] ids, EdgeQueryListener listener) {
        query("MATCH ()-[r]->() WHERE r.relId IN $param RETURN r as edge",
                Map.of("param", Arrays.asList(ids)), row -> listener.edgeFound((GraphRelationship) row.get("edge")));
    }

    @Override
    public void getNodes(Collection<String> ids, NodeQueryListener listener) {
        query("MATCH (n) WHERE elementId(n) IN $param RETURN n", Map.of("param", new ArrayList<>(ids)),
                row -> listener.nodeFound((GraphNode) row.get("n")));
    }

    @Override
    public void getNeighboursWithLabels(Collection<String> labels, String nodeId, NodeEdgeQueryListener listener,
            int maxNodes) {
        Map<String, Object> parameters = new HashMap<>();
        parameters.put("labels", new ArrayList<>(labels));
        parameters.put("nodeId", nodeId);
        emitNeighbours(
                "MATCH (n)-[r]-(m) WHERE elementId(n) = $nodeId AND ANY(l IN LABELS(m) WHERE l IN $labels) RETURN m as node, r as edge",
                parameters, listener, maxNodes);
    }

    @Override
    public void getNeighbours(String id, NodeEdgeQueryListener listener, int maxNodes) {
        emitNeighbours("MATCH (n)-[r]-(m) WHERE elementId(n) = $param RETURN m as node, r as edge",
                Map.of("param", id), listener, maxNodes);
    }

    @Override
    public void getNeighboursWithRelationships(Collection<String> relationships, String nodeId,
            NodeEdgeQueryListener listener, int maxNodes) {
        String query = "MATCH (n)-[r:$types]-(m) WHERE elementId(n) = $nodeId RETURN m as node, r as edge";
        query = relationships.isEmpty() ? query.replace(":$types", "")
                : query.replace("$types", relationships.stream().collect(Collectors.joining("|")));
        emitNeighbours(query, Map.of("nodeId", nodeId), listener, maxNodes);
    }

    private void emitNeighbours(String query, Map<String, Object> parameters, NodeEdgeQueryListener listener,
            int maxNodes) {
        if (maxNodes == -1) {
            query(query, parameters, row -> listener.nodeFound((GraphNode) row.get("node"))
                    && listener.edgeFound((GraphRelationship) row.get("edge")));
        } else {
            emitTopNeighbours(query, parameters, listener, maxNodes);
        }
    }

    private static class NodeRels implements Comparable<NodeRels> {
        GraphNode node;
        List<GraphRelationship> rels = new ArrayList<>();

        private NodeRels(GraphNode node) {
            this.node = node;
        }

        @Override
        public int compareTo(NodeRels o) {
            return Integer.compare(o.rels.size(), this.rels.size());
        }
    }

    /**
     * Emits the neighbours with more relationships to the node.
     */
    private void emitTopNeighbours(String query, Map<String, Object> parameters, NodeEdgeQueryListener listener,
            int top) {
        Map<String, NodeRels> edgeMap = new LinkedHashMap<>();
        query(query, parameters, row -> {
            GraphNode node = (GraphNode) row.get("node");
            edgeMap.computeIfAbsent(node.getId(), id -> new NodeRels(node)).rels
                    .add((GraphRelationship) row.get("edge"));
            return true;
        });
        List<NodeRels> list = new ArrayList<>(edgeMap.values());
        Collections.sort(list);
        int added = 0;
        for (NodeRels nodeRels : list) {
            listener.nodeFound(nodeRels.node);
            for (GraphRelationship edge : nodeRels.rels) {
                listener.edgeFound(edge);
            }
            if (++added == top)
                break;
        }
    }

    @Override
    public void getConnections(Set<String> ids, EdgeQueryListener listener) {
        query("MATCH (n)-[r]-(m) WHERE elementId(n) IN $param AND elementId(m) IN $param RETURN r as edge",
                Map.of("param", new ArrayList<>(ids)),
                row -> listener.edgeFound((GraphRelationship) row.get("edge")));
    }

    @Override
    public void getPaths(String source, String target, int maxDistance, PathQueryListener listener) {
        Map<String, Object> parameters = new HashMap<>();
        parameters.put("source", source);
        parameters.put("target", target);
        query("MATCH p = allShortestPaths((n1)-[*1.." + maxDistance + "]-(n2))"
                + " WHERE elementId(n1) = $source AND elementId(n2) = $target RETURN p", parameters,
                row -> listener.pathFound((GraphPath) row.get("p")));
    }

    @Override
    public void search(String param, NodeQueryListener listener) {
        query("MATCH (n) WHERE ANY(prop IN keys(n) WHERE toUpper(toStringOrNull(n[prop])) CONTAINS $param) RETURN n",
                Map.of("param", param.toUpperCase()), row -> listener.nodeFound((GraphNode) row.get("n")));
    }

    @Override
    public void findConnections(String id, ConnectionQueryListener listener) {
        Map<String, Integer> accum = new HashMap<>();
        // only the ids and the labels of the neighbours are read, not their properties and relationships
        query("MATCH (n)--(m) WHERE elementId(n) = $param RETURN DISTINCT elementId(m) AS neighbour, "
                + "LABELS(m) AS labels",
                Map.of("param", id), row -> {
                    for (Object label : (Collection<?>) row.get("labels")) {
                        accum.merge(label.toString(), 1, Integer::sum);
                    }
                    return true;
                });
        for (Entry<String, Integer> entry : accum.entrySet()) {
            listener.connectionsFound(entry.getKey(), entry.getValue());
        }
    }

    @Override
    public void findRelationships(String id, ConnectionQueryListener listener) {
        Map<String, Integer> accum = new HashMap<>();
        // only the types are read, not the relationships and their nodes
        query("MATCH (n)-[r]-() WHERE elementId(n) = $param RETURN type(r) AS type", Map.of("param", id), row -> {
            accum.merge((String) row.get("type"), 1, Integer::sum);
            return true;
        });
        for (Entry<String, Integer> entry : accum.entrySet()) {
            listener.connectionsFound(entry.getKey(), entry.getValue());
        }
    }

    @Override
    public List<GraphNode> search(String label, Map<String, Object> params) {
        List<GraphNode> result = new ArrayList<>();
        search(label, params, node -> result.add(node));
        return result;
    }

    @Override
    public void search(String label, Map<String, Object> params, NodeQueryListener listener, String... ordering) {
        StringBuilder queryBuilder = new StringBuilder();
        queryBuilder.append("MATCH (n:").append(label).append(") ");
        if (!params.isEmpty()) {
            queryBuilder.append(" WHERE ");
            Iterator<String> iterator = params.keySet().iterator();
            while (iterator.hasNext()) {
                String name = iterator.next();
                queryBuilder.append(" n.").append(name).append(" = $").append(name);
                if (iterator.hasNext()) {
                    queryBuilder.append(" AND ");
                }
            }
        }
        queryBuilder.append(" RETURN n ");

        if (ordering.length > 0) {
            queryBuilder.append(" ORDER BY ");
            queryBuilder.append(Arrays.stream(ordering).map(o -> "n." + o).collect(Collectors.joining(", ")));
        }

        query(queryBuilder.toString(), params, row -> listener.nodeFound((GraphNode) row.get("n")));
    }

    @Override
    public void findLabels(LabelQueryListener listener) {
        StringBuilder query = new StringBuilder();
        query.append(" MATCH (n) ");
        query.append(" WITH DISTINCT labels(n) AS labels ");
        query.append(" UNWIND labels AS label ");
        query.append(" RETURN DISTINCT label ");
        query.append(" ORDER BY label ");

        query(query.toString(), Collections.emptyMap(), row -> {
            listener.labelFound((String) row.get("label"));
            return true;
        });
    }

    @Override
    public void findLinks(ExportLinksQuery query, LinkQueryListener listener) {
        try {
            if (query.getNumOfLinks() == 2) {
                findLinks(query.getTypes(0), query.getTypes(1), query.getDistance(0), listener);
            } else {
                findLinksChain(query, listener);
            }
        } catch (Exception e) {
            LOGGER.error("Error executing query.", e);
        }
    }

    /**
     * Finds the pairs of nodes with the given labels linked by a path with an
     * exact number of relationships. It is the Cypher query
     * "MATCH (a)-[*distance]-(b) WHERE (a:A1 OR a:A2) AND (b:B1 OR b:B2) RETURN DISTINCT a, b",
     * without going through every path, see {@link GraphLinkFinder}.
     */
    private void findLinks(List<String> labels1, List<String> labels2, int distance, LinkQueryListener listener) {
        Map<RID, Vertex> nodes1 = getNodesWithLabels(labels1);
        Map<RID, Vertex> nodes2 = getNodesWithLabels(labels2);
        // the paths have no direction: start from the side with less nodes
        boolean reversed = nodes2.size() < nodes1.size();
        Map<RID, Vertex> starts = reversed ? nodes2 : nodes1;
        Map<RID, Vertex> ends = reversed ? nodes1 : nodes2;

        GraphLinkFinder finder = new GraphLinkFinder();
        Converter converter = new Converter();
        for (Vertex start : starts.values()) {
            for (RID id : finder.find(start, distance)) {
                Vertex end = ends.get(id);
                if (end != null) {
                    GraphNode startNode = converter.toIped(start);
                    GraphNode endNode = converter.toIped(end);
                    listener.linkFound(reversed ? endNode : startNode, reversed ? startNode : endNode);
                }
            }
        }
    }

    private Map<RID, Vertex> getNodesWithLabels(List<String> labels) {
        Map<RID, Vertex> nodes = new LinkedHashMap<>();
        String where = labels.stream().map(label -> "n:" + label).collect(Collectors.joining(" OR "));
        try (ResultSet result = database.query(CYPHER, "MATCH (n) WHERE " + where + " RETURN n")) {
            while (result.hasNext()) {
                Vertex vertex = result.next().getProperty("n");
                nodes.put(vertex.getIdentity(), vertex);
            }
        }
        return nodes;
    }

    private void findLinksChain(ExportLinksQuery query, LinkQueryListener listener) {
        StringBuilder queryBuilder = new StringBuilder("MATCH ");
        StringBuilder whereBuilder = new StringBuilder(" WHERE ");
        StringBuilder returnBuilder = new StringBuilder(" RETURN DISTINCT ");

        int numOfLinks = query.getNumOfLinks();
        for (int index = 0; index < numOfLinks; index++) {
            List<String> types = query.getTypes(index);

            String node = "n_" + index;
            queryBuilder.append("(").append(node).append(")");

            Iterator<String> iterator = types.iterator();
            whereBuilder.append("(");
            while (iterator.hasNext()) {
                String type = iterator.next();
                whereBuilder.append(node).append(":").append(type).append(" ");
                if (iterator.hasNext()) {
                    whereBuilder.append("OR ");
                }
            }
            whereBuilder.append(")");

            returnBuilder.append(node);
            if (index + 1 < numOfLinks) {
                int distance = query.getDistance(index);
                queryBuilder.append("-[*").append(distance).append("]-");
                returnBuilder.append(",");
                whereBuilder.append(" AND ");
            }
        }

        queryBuilder.append(whereBuilder).append(returnBuilder);

        query(queryBuilder.toString(), Collections.emptyMap(), row -> {
            for (int index = 0; index < numOfLinks - 1; index++) {
                listener.linkFound((GraphNode) row.get("n_" + index), (GraphNode) row.get("n_" + (index + 1)));
            }
            return true;
        });
    }

    @Override
    public void searchPaths(String query, Map<String, Object> params, PathQueryListener listener) {
        query(query, params, row -> listener.pathFound((GraphPath) row.get("path")));
    }

    @Override
    public void advancedSearch(String query, FreeQueryListener listener) {
        try (ResultSet result = database.query(CYPHER, query, Collections.emptyMap())) {
            if (result.hasNext()) {
                streamResults(result, listener);
            } else {
                // there is no row to take the columns from
                List<String> columns = OpenCypherQueryEngine.declaredColumns((DatabaseInternal) database, query);
                listener.columnsFound(columns != null ? columns : Collections.emptyList());
            }
        } catch (QueryNotIdempotentException e) {
            throw new GraphQueryException("Only queries that read the graph are allowed.", e);
        } catch (RuntimeException e) {
            throw new GraphQueryException(e.getLocalizedMessage(), e);
        }
    }

    /**
     * @param results
     *            with at least one row
     */
    static void streamResults(Iterator<Result> results, FreeQueryListener listener) {
        Result row = results.next();
        listener.columnsFound(new ArrayList<>(row.getPropertyNames()));
        // rows are delivered as they are read, and the converter keeps a limited number of nodes
        Converter converter = new Converter();
        listener.resultFound(converter.toRow(row));
        while (results.hasNext()) {
            listener.resultFound(converter.toRow(results.next()));
        }
    }

    @Override
    public void getRelationships(Collection<String> ids, EdgeQueryListener listener) {
        query("MATCH ()-[r]->() WHERE elementId(r) IN $param RETURN r", Map.of("param", new ArrayList<>(ids)),
                row -> listener.edgeFound((GraphRelationship) row.get("r")));
    }

    @Override
    public int deleteRelationshipsFromDatasource(String evidenceUUID) {
        long[] deletions = { 0 };
        database.transaction(() -> {
            try (ResultSet result = database.command(CYPHER, "MATCH ()-[r]->() WHERE r." + GraphTask.RELATIONSHIP_SOURCE
                    + " = $param DELETE r RETURN count(r) as size", Map.of("param", evidenceUUID))) {
                read(result, row -> {
                    deletions[0] += ((Number) row.get("size")).longValue();
                    return true;
                });
            }
        });
        return (int) deletions[0];
    }

}
