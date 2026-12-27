package iped.engine.graph;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.zip.GZIPOutputStream;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.arcadedb.query.sql.executor.Result;
import com.arcadedb.query.sql.executor.ResultInternal;

/**
 * Writes the CSVs of two small cases with {@link GraphFileWriter}, imports
 * them into one database with {@link GraphImportRunner}, as it is done for a
 * multicase, and checks the queries of {@link GraphServiceImpl}.
 * <p>
 * The graph, where the number is the relId of the relationship:
 *
 * <pre>
 * alice -message(1,2)-> bob      bob -message(3)-> alice
 * bob -call(4)-> carol           carol -message(6)-> carol
 * alice -contact(5)-> phone      erin -message(7)-> bob (second case)
 * dave has no relationship
 * </pre>
 */
public class GraphServiceImplTest {

    private static final String PERSON = "PERSON";
    private static final String PHONE = "PHONE";
    private static final String ACCOUNT = "userAccount";
    private static final String NUMBER = "phoneNumber";

    private static final String EVIDENCE_1 = "evidence-1";
    private static final String EVIDENCE_2 = "evidence-2";
    private static final String EVIDENCE_3 = "evidence-3";

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private File dbDir;
    private GraphServiceImpl service;

    private String alice, bob, carol, dave, erin, phone;

    @Before
    public void setUp() throws Exception {
        File csv1 = tempFolder.newFolder("case1");
        File csv2 = tempFolder.newFolder("case2");
        dbDir = new File(tempFolder.getRoot(), "db");

        try (GraphFileWriter writer = new GraphFileWriter(csv1, null)) {
            Map<String, Object> props = new LinkedHashMap<>();
            props.put("userName", "Alice \"A\" Ação");
            props.put("userNotes", "line 1\nline 2, with comma");
            props.put("aliases", new ArrayList<>(Arrays.asList("al", "ali")));
            writer.writeNode(PERSON, ACCOUNT, "alice", props);

            props = new LinkedHashMap<>();
            props.put("userName", "Bob");
            // a value that is empty in every node
            props.put("userNotes", "");
            writer.writeNode(PERSON, ACCOUNT, "bob", props);

            // written after the nodes above, which do not have this field
            props = new LinkedHashMap<>();
            props.put("userName", "Carol");
            props.put("organization", "日本語 org");
            writer.writeNode(PERSON, ACCOUNT, "carol", props);

            writer.writeNode(PERSON, ACCOUNT, "dave");
            writer.writeNode(PHONE, NUMBER, "5550001");

            writeRelationship(writer, "alice", "bob", "message", 1, EVIDENCE_1);
            writeRelationship(writer, "alice", "bob", "message", 2, EVIDENCE_1);
            writeRelationship(writer, "bob", "alice", "message", 3, EVIDENCE_1);
            writeRelationship(writer, "bob", "carol", "call", 4, EVIDENCE_2);
            writeRelationship(writer, "carol", "carol", "message", 6, EVIDENCE_1);
            writer.writeRelationship(PERSON, ACCOUNT, "alice", PHONE, NUMBER, "5550001", "contact",
                    relationshipProps(5, EVIDENCE_2));
        }

        try (GraphFileWriter writer = new GraphFileWriter(csv2, null)) {
            // already in the first case: this one must be skipped
            Map<String, Object> props = new LinkedHashMap<>();
            props.put("userName", "Bob of the second case");
            writer.writeNode(PERSON, ACCOUNT, "bob", props);

            props = new LinkedHashMap<>();
            props.put("userName", "Erin");
            writer.writeNode(PERSON, ACCOUNT, "erin", props);

            writeRelationship(writer, "erin", "bob", "message", 7, EVIDENCE_3);
        }
        // the CSVs of a finished case are compressed
        new GraphFileWriter(csv2, null).compressGeneratedCSVFiles();

        new GraphImportRunner(null, csv1, csv2).run(dbDir);

        service = new GraphServiceImpl();
        service.start(dbDir, true);

        alice = getId("alice");
        bob = getId("bob");
        carol = getId("carol");
        dave = getId("dave");
        erin = getId("erin");
        phone = service.search(PHONE, Collections.emptyMap()).get(0).getId();
    }

    @After
    public void tearDown() {
        if (service != null) {
            service.stop();
        }
    }

    private static Map<String, Object> relationshipProps(int relId, String dataSource) {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put(GraphTask.RELATIONSHIP_SOURCE, dataSource);
        props.put(GraphTask.RELATIONSHIP_ID, relId);
        return props;
    }

    private static void writeRelationship(GraphFileWriter writer, String from, String to, String type, int relId,
            String dataSource) throws Exception {
        writer.writeRelationship(PERSON, ACCOUNT, from, PERSON, ACCOUNT, to, type,
                relationshipProps(relId, dataSource));
    }

    private String getId(String account) {
        List<GraphNode> nodes = service.search(PERSON, new HashMap<>(Map.of(ACCOUNT, account)));
        assertEquals(account, 1, nodes.size());
        return nodes.get(0).getId();
    }

    private GraphNode getNode(String id) {
        List<GraphNode> nodes = new ArrayList<>();
        service.getNodes(List.of(id), nodes::add);
        assertEquals(1, nodes.size());
        return nodes.get(0);
    }

    /** Collects the nodes and relationships of the neighbours of a node. */
    private static class Neighbours implements NodeEdgeQueryListener {

        Set<String> nodes = new TreeSet<>();
        Set<String> relIds = new TreeSet<>();

        @Override
        public boolean nodeFound(GraphNode node) {
            nodes.add(node.getId());
            return true;
        }

        @Override
        public boolean edgeFound(GraphRelationship edge) {
            relIds.add((String) edge.getProperty(GraphTask.RELATIONSHIP_ID));
            return true;
        }
    }

    private Set<String> getRelIds(java.util.function.Consumer<EdgeQueryListener> query) {
        Set<String> relIds = new TreeSet<>();
        query.accept(edge -> relIds.add((String) edge.getProperty(GraphTask.RELATIONSHIP_ID)));
        return relIds;
    }

    private static Set<String> setOf(String... values) {
        return new TreeSet<>(Arrays.asList(values));
    }

    @Test
    public void testImportedNodes() {
        assertEquals(5, service.search(PERSON, Collections.emptyMap()).size());
        assertEquals(1, service.search(PHONE, Collections.emptyMap()).size());

        GraphNode node = getNode(alice);
        assertEquals(List.of(PERSON), node.getLabels());
        assertEquals("alice", node.getProperty(ACCOUNT));
        // quotes and line breaks are replaced when the CSV is written
        assertEquals("Alice 'A' Ação", node.getProperty("userName"));
        assertEquals("line 1 line 2, with comma", node.getProperty("userNotes"));
        assertEquals("al;ali", node.getProperty("aliases"));
        assertNotNull(node.getProperty("nodeId"));
        assertFalse(node.hasProperty("organization"));
        assertNull(node.getProperty("organization"));

        // empty values are not stored
        node = getNode(bob);
        assertFalse(node.hasProperty("userNotes"));
        // the node of the first case is kept
        assertEquals("Bob", node.getProperty("userName"));

        assertEquals("日本語 org", getNode(carol).getProperty("organization"));
    }

    @Test
    public void testDegree() {
        assertEquals(4, getNode(alice).getDegree());
        assertEquals(5, getNode(bob).getDegree());
        // the relationship to itself counts once
        assertEquals(2, getNode(carol).getDegree());
        assertEquals(0, getNode(dave).getDegree());
        assertEquals(1, getNode(phone).getDegree());
    }

    @Test
    public void testGetNodes() {
        Set<String> ids = new TreeSet<>();
        service.getNodes(List.of(alice, dave, "#999:999"), node -> ids.add(node.getId()));
        assertEquals(setOf(alice, dave), ids);
    }

    @Test
    public void testRelationships() {
        List<GraphRelationship> edges = new ArrayList<>();
        service.getEdges(new String[] { "4" }, edges::add);
        assertEquals(1, edges.size());
        GraphRelationship call = edges.get(0);
        assertEquals("call", call.getType());
        assertEquals(bob, call.getStartNodeId());
        assertEquals(carol, call.getEndNodeId());
        assertEquals("Bob", call.getStartNode().getProperty("userName"));
        assertEquals(EVIDENCE_2, call.getProperty(GraphTask.RELATIONSHIP_SOURCE));

        assertEquals(setOf("1", "7"), getRelIds(listener -> service.getEdges(new String[] { "1", "7", "99" }, listener)));

        edges.clear();
        service.getRelationships(List.of(call.getId()), edges::add);
        assertEquals(1, edges.size());
        assertEquals(call, edges.get(0));
        assertEquals("4", edges.get(0).getProperty(GraphTask.RELATIONSHIP_ID));
    }

    @Test
    public void testNeighbours() {
        Neighbours neighbours = new Neighbours();
        service.getNeighbours(alice, neighbours, -1);
        assertEquals(setOf(bob, phone), neighbours.nodes);
        assertEquals(setOf("1", "2", "3", "5"), neighbours.relIds);

        // only the neighbour with more relationships
        neighbours = new Neighbours();
        service.getNeighbours(alice, neighbours, 1);
        assertEquals(setOf(bob), neighbours.nodes);
        assertEquals(setOf("1", "2", "3"), neighbours.relIds);

        neighbours = new Neighbours();
        service.getNeighbours(carol, neighbours, -1);
        assertEquals(setOf(bob, carol), neighbours.nodes);
        assertEquals(setOf("4", "6"), neighbours.relIds);

        neighbours = new Neighbours();
        service.getNeighbours(dave, neighbours, -1);
        assertTrue(neighbours.nodes.isEmpty());

        neighbours = new Neighbours();
        service.getNeighboursWithLabels(List.of(PHONE), alice, neighbours, -1);
        assertEquals(setOf(phone), neighbours.nodes);
        assertEquals(setOf("5"), neighbours.relIds);

        neighbours = new Neighbours();
        service.getNeighboursWithRelationships(List.of("call", "contact"), bob, neighbours, -1);
        assertEquals(setOf(carol), neighbours.nodes);
        assertEquals(setOf("4"), neighbours.relIds);

        neighbours = new Neighbours();
        service.getNeighboursWithRelationships(Collections.emptyList(), bob, neighbours, -1);
        assertEquals(setOf(alice, carol, erin), neighbours.nodes);
    }

    @Test
    public void testConnections() {
        assertEquals(setOf("1", "2", "3"),
                getRelIds(listener -> service.getConnections(Set.of(alice, bob, dave), listener)));
        assertEquals(setOf("4", "6"), getRelIds(listener -> service.getConnections(Set.of(bob, carol), listener)));

        Map<String, Integer> found = new TreeMap<>();
        service.findConnections(alice, found::put);
        assertEquals(Map.of(PERSON, 1, PHONE, 1), found);

        found.clear();
        service.findConnections(bob, found::put);
        assertEquals(Map.of(PERSON, 3), found);

        found.clear();
        service.findRelationships(alice, found::put);
        assertEquals(Map.of("message", 3, "contact", 1), found);
    }

    @Test
    public void testPaths() {
        List<GraphPath> paths = new ArrayList<>();
        service.getPaths(alice, carol, 3, paths::add);
        // one for each of the relationships between alice and bob
        assertEquals(3, paths.size());
        Set<String> relIds = new TreeSet<>();
        for (GraphPath path : paths) {
            assertEquals(2, path.length());
            assertEquals(alice, path.startNode().getId());
            assertEquals(carol, path.endNode().getId());
            assertEquals(bob, path.nodes().get(1).getId());
            assertEquals("4", path.relationships().get(1).getProperty(GraphTask.RELATIONSHIP_ID));
            relIds.add((String) path.relationships().get(0).getProperty(GraphTask.RELATIONSHIP_ID));

            List<Object> elements = new ArrayList<>();
            path.forEach(elements::add);
            assertEquals(5, elements.size());
            assertTrue(elements.get(0) instanceof GraphNode);
            assertTrue(elements.get(1) instanceof GraphRelationship);
        }
        assertEquals(setOf("1", "2", "3"), relIds);

        paths.clear();
        service.getPaths(alice, carol, 1, paths::add);
        assertTrue(paths.isEmpty());

        service.getPaths(alice, dave, 5, paths::add);
        assertTrue(paths.isEmpty());

        service.searchPaths("MATCH path = (a)-[r:call]->(b) WHERE a.userAccount = $account RETURN path",
                Map.of("account", "bob"), paths::add);
        assertEquals(1, paths.size());
        assertEquals(carol, paths.get(0).endNode().getId());
    }

    @Test
    public void testSearch() {
        Set<String> ids = new TreeSet<>();
        service.search("ação", node -> ids.add(node.getId()));
        assertEquals(setOf(alice), ids);

        ids.clear();
        service.search("555", node -> ids.add(node.getId()));
        assertEquals(setOf(phone), ids);

        ids.clear();
        service.search("no such text", node -> ids.add(node.getId()));
        assertTrue(ids.isEmpty());

        List<String> names = new ArrayList<>();
        service.search(PERSON, Collections.emptyMap(), node -> names.add((String) node.getProperty(ACCOUNT)),
                ACCOUNT);
        assertEquals(List.of("alice", "bob", "carol", "dave", "erin"), names);

        assertTrue(service.search("NO_SUCH_LABEL", Collections.emptyMap()).isEmpty());

        List<String> labels = new ArrayList<>();
        service.findLabels(labels::add);
        assertEquals(List.of(PERSON, PHONE), labels);

        List<String> top = service.getMoreConnectedNodes(2);
        assertEquals(bob, top.get(0));
        assertEquals(alice, top.get(1));
        // nodes without relationships are left out
        assertEquals(5, service.getMoreConnectedNodes(10).size());
    }

    private Set<String> findLinks(List<String> labels1, List<String> labels2, int distance) {
        ExportLinksQuery query = new ExportLinksQuery(2);
        query.addTypes(labels1, distance);
        query.addTypes(labels2);
        Set<String> links = new TreeSet<>();
        service.findLinks(query, (node1, node2) -> {
            assertTrue(labels1.containsAll(node1.getLabels()));
            assertTrue(labels2.containsAll(node2.getLabels()));
            assertTrue(links.add(node1.getProperty("nodeId") + " " + node2.getProperty("nodeId")));
        });
        return links;
    }

    /** The links given by the query that goes through every path. */
    private Set<String> findLinksWithCypher(List<String> labels1, List<String> labels2, int distance) {
        Set<String> links = new TreeSet<>();
        service.advancedSearch("MATCH (a)-[*" + distance + "]-(b) WHERE (a:" + String.join(" OR a:", labels1)
                + ") AND (b:" + String.join(" OR b:", labels2) + ") RETURN DISTINCT a.nodeId AS a, b.nodeId AS b",
                new FreeQueryListener() {
                    @Override
                    public void columnsFound(List<String> columns) {
                    }

                    @Override
                    public void resultFound(Map<String, Object> next) {
                        links.add(next.get("a") + " " + next.get("b"));
                    }
                });
        return links;
    }

    @Test
    public void testFindLinks() {
        String aliceId = (String) getNode(alice).getProperty("nodeId");
        String bobId = (String) getNode(bob).getProperty("nodeId");
        String phoneId = (String) getNode(phone).getProperty("nodeId");

        assertEquals(setOf(aliceId + " " + phoneId), findLinks(List.of(PERSON), List.of(PHONE), 1));
        assertEquals(setOf(phoneId + " " + aliceId), findLinks(List.of(PHONE), List.of(PERSON), 1));
        assertEquals(setOf(bobId + " " + phoneId), findLinks(List.of(PERSON), List.of(PHONE), 2));

        List<List<String>> labels = List.of(List.of(PERSON), List.of(PHONE), List.of(PERSON, PHONE));
        for (int distance = 1; distance <= 5; distance++) {
            for (List<String> labels1 : labels) {
                for (List<String> labels2 : labels) {
                    Set<String> expected = findLinksWithCypher(labels1, labels2, distance);
                    assertEquals(labels1 + " " + labels2 + " " + distance, expected,
                            findLinks(labels1, labels2, distance));
                    if (distance <= 3 && labels1.contains(PERSON) && labels2.contains(PERSON)) {
                        assertFalse(expected.isEmpty());
                    }
                }
            }
        }
    }

    @Test
    public void testFindLinksChain() {
        ExportLinksQuery query = new ExportLinksQuery(3);
        query.addTypes(List.of(PHONE), 1);
        query.addTypes(List.of(PERSON), 1);
        query.addTypes(List.of(PERSON));
        Set<String> links = new HashSet<>();
        service.findLinks(query, (node1, node2) -> links.add(node1.getId() + " " + node2.getId()));
        assertEquals(Set.of(phone + " " + alice, alice + " " + bob), links);
    }

    @Test
    public void findLinksGivesTheErrorOfTheListener() {
        ExportLinksQuery query = new ExportLinksQuery(2);
        query.addTypes(List.of(PERSON), 1);
        query.addTypes(List.of(PERSON));
        // like a link that could not be written to the exported file
        assertThrows(java.io.UncheckedIOException.class, () -> service.findLinks(query, (node1, node2) -> {
            throw new java.io.UncheckedIOException(new java.io.IOException("disk full"));
        }));
    }

    @Test
    public void findLinksStopsWhenTheListenerCancels() {
        ExportLinksQuery query = new ExportLinksQuery(2);
        query.addTypes(List.of(PERSON), 1);
        query.addTypes(List.of(PERSON));
        List<String> links = new ArrayList<>();
        assertThrows(java.util.concurrent.CancellationException.class, () -> service.findLinks(query, (node1, node2) -> {
            links.add(node1.getId());
            throw new java.util.concurrent.CancellationException();
        }));
        assertEquals(1, links.size());
    }

    @Test
    public void testFindLinksChainGivesTheLinksOfTheCypherQuery() {
        List<List<String>> labels = List.of(List.of(PERSON), List.of(PHONE), List.of(PERSON, PHONE));
        int chains = 0;
        for (int groups = 3; groups <= 4; groups++) {
            int[] choice = new int[2 * groups - 1];
            do {
                ExportLinksQuery query = new ExportLinksQuery(groups);
                StringBuilder match = new StringBuilder("MATCH ");
                StringBuilder where = new StringBuilder(" WHERE ");
                StringBuilder returned = new StringBuilder(" RETURN DISTINCT ");
                for (int i = 0; i < groups; i++) {
                    List<String> types = labels.get(choice[2 * i]);
                    match.append("(n").append(i).append(")");
                    where.append(i > 0 ? " AND (" : "(").append("n").append(i).append(":")
                            .append(String.join(" OR n" + i + ":", types)).append(")");
                    returned.append(i > 0 ? ", " : "").append("n").append(i).append(".nodeId AS n").append(i);
                    if (i < groups - 1) {
                        int distance = choice[2 * i + 1] + 1;
                        query.addTypes(types, distance);
                        match.append("-[*").append(distance).append("]-");
                    } else {
                        query.addTypes(types);
                    }
                }
                int numOfGroups = groups;
                Set<String> expected = new TreeSet<>();
                service.advancedSearch(match.toString() + where + returned, new FreeQueryListener() {
                    @Override
                    public void columnsFound(List<String> columns) {
                    }

                    @Override
                    public void resultFound(Map<String, Object> next) {
                        for (int i = 0; i < numOfGroups - 1; i++) {
                            expected.add(i + ": " + next.get("n" + i) + " " + next.get("n" + (i + 1)));
                        }
                    }
                });
                // the position of the link in the chain is not given: found by the labels,
                // which are different when the same nodes are linked at two positions
                List<String> found = new ArrayList<>();
                service.findLinks(query,
                        (node1, node2) -> found.add(node1.getProperty("nodeId") + " " + node2.getProperty("nodeId")));
                Set<String> expectedLinks = new TreeSet<>();
                expected.forEach(link -> expectedLinks.add(link.substring(link.indexOf(' ') + 1)));
                String message = match.toString() + where;
                assertEquals(message, expectedLinks, new TreeSet<>(found));
                // each link once at each position
                assertEquals(message, expected.size(), found.size());
                chains += expected.isEmpty() ? 0 : 1;
            } while (next(choice, labels.size(), groups == 3 ? 3 : 2));
        }
        assertTrue(chains > 50);
    }

    /**
     * Sets the next combination of choices of labels, at even positions, and of
     * distances.
     */
    private static boolean next(int[] choice, int numOfLabels, int numOfDistances) {
        for (int i = 0; i < choice.length; i++) {
            if (++choice[i] < (i % 2 == 0 ? numOfLabels : numOfDistances)) {
                return true;
            }
            choice[i] = 0;
        }
        return false;
    }

    private static class FreeQuery implements FreeQueryListener {

        List<String> columns;
        List<Map<String, Object>> rows = new ArrayList<>();

        @Override
        public void columnsFound(List<String> columns) {
            this.columns = columns;
        }

        @Override
        public void resultFound(Map<String, Object> next) {
            rows.add(next);
        }
    }

    @Test
    public void advancedSearchDeliversRowsBeforeReadingAhead() {
        FreeQuery listener = new FreeQuery();
        var results = java.util.stream.IntStream.range(0, 1000).<Result>mapToObj(i -> {
            assertEquals(i, listener.rows.size());
            if (i > 0) {
                assertEquals(List.of("n"), listener.columns);
                assertEquals(i - 1, listener.rows.get(i - 1).get("n"));
            }
            ResultInternal row = new ResultInternal();
            row.setProperty("n", i);
            return row;
        });
        GraphServiceImpl.streamResults(results.iterator(), listener);
        assertEquals(1000, listener.rows.size());

        FreeQuery empty = new FreeQuery();
        service.advancedSearch("MATCH (n:PERSON) WHERE n.userAccount = 'missing' RETURN n", empty);
        assertEquals(List.of("n"), empty.columns);
        assertTrue(empty.rows.isEmpty());

        empty = new FreeQuery();
        service.advancedSearch("MATCH (n:PERSON)-[r]->(m) WHERE n.userAccount = 'missing' "
                + "RETURN n.userName AS name, r, count(*)", empty);
        assertEquals(List.of("name", "r", "count(*)"), empty.columns);
        assertTrue(empty.rows.isEmpty());
    }

    @Test
    public void testAdvancedSearch() {
        FreeQuery result = new FreeQuery();
        service.advancedSearch("MATCH (n:PERSON)-[r:call]->(m) RETURN n, r, m.userAccount AS account, "
                + "collect(m) AS list, count(*) AS total", result);
        assertEquals(List.of("n", "r", "account", "list", "total"), result.columns);
        assertEquals(1, result.rows.size());
        Map<String, Object> row = result.rows.get(0);
        assertEquals(bob, ((GraphNode) row.get("n")).getId());
        assertEquals("call", ((GraphRelationship) row.get("r")).getType());
        assertEquals("carol", row.get("account"));
        assertEquals(carol, ((GraphNode) ((List<?>) row.get("list")).get(0)).getId());
        assertEquals(1L, ((Number) row.get("total")).longValue());

        result = new FreeQuery();
        service.advancedSearch("MATCH p = (a)-[:contact]->(b) RETURN p", result);
        GraphPath path = (GraphPath) result.rows.get(0).get("p");
        assertEquals(alice, path.startNode().getId());
        assertEquals(phone, path.endNode().getId());

        assertThrows(GraphQueryException.class, () -> service.advancedSearch("MATCH (n) RETURN m", new FreeQuery()));
        assertThrows(GraphQueryException.class, () -> service.advancedSearch("not a query", new FreeQuery()));
    }

    /**
     * A node returned in many rows is read only once: reading it takes a time
     * proportional to its number of relationships.
     */
    @Test
    public void testAdvancedSearchReadsRepeatedNodeOnce() {
        FreeQuery result = new FreeQuery();
        service.advancedSearch("MATCH (n)-[r]->(m) WHERE n.userAccount = 'alice' RETURN n, r, m", result);
        assertEquals(3, result.rows.size());
        Object node = result.rows.get(0).get("n");
        assertEquals(alice, ((GraphNode) node).getId());
        for (Map<String, Object> row : result.rows) {
            assertSame(node, row.get("n"));
            assertSame(node, ((GraphRelationship) row.get("r")).getStartNode());
        }
    }

    @Test
    public void testAdvancedSearchCannotWrite() {
        // also when the database is open for writing, as in the processing
        service.stop();
        service.start(dbDir, false);

        for (String query : List.of("CREATE (n:PERSON {userAccount: 'mallory'}) RETURN n",
                "MATCH (n:PERSON) SET n.userName = 'changed' RETURN n", "MATCH (n:PERSON) DETACH DELETE n",
                "MATCH ()-[r]->() DELETE r")) {
            GraphQueryException e = assertThrows(query, GraphQueryException.class,
                    () -> service.advancedSearch(query, new FreeQuery()));
            assertEquals("Only queries that read the graph are allowed.", e.getMessage());
        }
        assertEquals(5, service.search(PERSON, Collections.emptyMap()).size());
        assertEquals("Bob", getNode(bob).getProperty("userName"));
        assertEquals(5, getNode(bob).getDegree());
    }

    @Test
    public void testDeleteRelationshipsFromDatasource() {
        service.stop();
        service.start(dbDir, false);

        assertEquals(2, service.deleteRelationshipsFromDatasource(EVIDENCE_2));
        assertEquals(0, service.deleteRelationshipsFromDatasource(EVIDENCE_2));
        assertEquals(0, service.deleteRelationshipsFromDatasource("no such evidence"));

        assertTrue(getRelIds(listener -> service.getEdges(new String[] { "4", "5" }, listener)).isEmpty());
        assertEquals(setOf("1", "2", "3", "6", "7"), getRelIds(
                listener -> service.getEdges(new String[] { "1", "2", "3", "4", "5", "6", "7" }, listener)));
        assertEquals(3, getNode(alice).getDegree());
        assertEquals(0, getNode(phone).getDegree());
        Neighbours neighbours = new Neighbours();
        service.getNeighbours(bob, neighbours, -1);
        assertEquals(setOf(alice, erin), neighbours.nodes);

        // the changes are kept
        service.stop();
        service.start(dbDir, true);
        assertEquals(1, getNode(carol).getDegree());
    }

    private static void writeGzip(File file, String content) throws Exception {
        try (OutputStream out = new GZIPOutputStream(new FileOutputStream(file))) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
        }
    }

    /**
     * CSVs as left by a previous version: compressed, with lines shorter than the
     * header and the backslashes escaped for the importer used then.
     */
    @Test
    public void testImportCSVsOfPreviousVersions() throws Exception {
        File csv = tempFolder.newFolder("old");
        writeGzip(new File(csv, "import-tool-args-iped.txt.gzip"),
                "--nodes=nodes_PERSON_headers_iped.csv,nodes_PERSON_iped.csv\r\n"
                        + "--relationships=relationships_message_headers_iped.csv,relationships_message_iped.csv\r\n");
        writeGzip(new File(csv, "nodes_PERSON_headers_iped.csv.gzip"),
                "nodeId:ID,label:LABEL,userName:string,userNotes:string,userAccount:string");
        writeGzip(new File(csv, "nodes_PERSON_iped.csv.gzip"),
                "\"id1\",\"PERSON\",\"short line\"\r\n" //
                        + "\"id2\",\"PERSON\",\"\",\"C:\\\\dir\",\"account, with comma\"\r\n" //
                        + "\"id3\",\"PERSON;OWNER\",\"two labels\",\"\",\"\"\r\n");
        writeGzip(new File(csv, "relationships_message_headers_iped.csv.gzip"),
                "start:START_ID,end:END_ID,type:TYPE,dataSource,relId");
        writeGzip(new File(csv, "relationships_message_iped.csv.gzip"),
                "\"id1\",\"id2\",\"message\",\"evidence\",\"10\"\r\n\"id2\",\"id3\",\"message\"\r\n");

        File db = new File(tempFolder.getRoot(), "old-db");
        new GraphImportRunner(null, csv).run(db);

        GraphServiceImpl old = new GraphServiceImpl();
        old.start(db, true);
        try {
            Map<String, GraphNode> nodes = new HashMap<>();
            for (GraphNode node : old.search(PERSON, Collections.emptyMap())) {
                nodes.put((String) node.getProperty("nodeId"), node);
            }
            assertEquals(Set.of("id1", "id2", "id3"), nodes.keySet());

            assertEquals("short line", nodes.get("id1").getProperty("userName"));
            assertEquals(Set.of("nodeId", "userName"), nodes.get("id1").getAllProperties().keySet());

            assertFalse(nodes.get("id2").hasProperty("userName"));
            assertEquals("C:\\\\dir", nodes.get("id2").getProperty("userNotes"));
            assertEquals("account, with comma", nodes.get("id2").getProperty(ACCOUNT));

            assertEquals(Set.of(PERSON, "OWNER"), new HashSet<>(nodes.get("id3").getLabels()));
            assertEquals(1, old.search("OWNER", Collections.emptyMap()).size());

            assertEquals(1, nodes.get("id1").getDegree());
            assertEquals(2, nodes.get("id2").getDegree());
            List<GraphRelationship> edges = new ArrayList<>();
            old.getEdges(new String[] { "10" }, edges::add);
            assertEquals(1, edges.size());
            assertEquals(nodes.get("id2").getId(), edges.get(0).getEndNodeId());
        } finally {
            old.stop();
        }
    }

    /**
     * First evidence: the owner has a contact with two accounts, and sent a message
     * to the second one.
     *
     * @param finished
     *            if false, the processing was interrupted after a commit
     */
    private static void writeFirstEvidence(File csv, boolean finished) throws Exception {
        GraphFileWriter writer = new GraphFileWriter(csv, null);
        writer.writeNode(PERSON, ACCOUNT, "owner1", new HashMap<>(Map.of("userName", "Owner 1")));
        String contact = writer.writeNode(PERSON, ACCOUNT, "111",
                new HashMap<>(Map.of("userName", "Contact in evidence 1")));
        writer.writeNodeReplace(PERSON, ACCOUNT, "222", contact);
        writer.writeNode(PERSON, ACCOUNT, "222");
        writeRelationship(writer, "owner1", "222", "message", 1, EVIDENCE_1);
        if (finished) {
            writer.close();
            writer.compressGeneratedCSVFiles();
        } else {
            writer.close(true);
        }
    }

    /**
     * Second evidence: another owner sent a message to the second account of the
     * contact of the first evidence, and has its first account with another name.
     */
    private static void writeSecondEvidence(File csv) throws Exception {
        writeSecondEvidence(csv, true);
    }

    /**
     * @param finished
     *            if false, the processing was interrupted after a commit
     */
    private static void writeSecondEvidence(File csv, boolean finished) throws Exception {
        GraphFileWriter writer = new GraphFileWriter(csv, null);
        writer.writeNode(PERSON, ACCOUNT, "owner2", new HashMap<>(Map.of("userName", "Owner 2")));
        writer.writeNode(PERSON, ACCOUNT, "222");
        writeRelationship(writer, "owner2", "222", "message", 2, EVIDENCE_2);
        writer.writeNode(PERSON, ACCOUNT, "111", new HashMap<>(Map.of("userName", "Contact in evidence 2")));
        writeRelationship(writer, "owner2", "111", "contact", 3, EVIDENCE_2);
        if (finished) {
            writer.close();
            writer.compressGeneratedCSVFiles();
        } else {
            writer.close(true);
        }
    }

    /**
     * @return the nodes and the relationships of the graph imported from the CSVs
     */
    private List<String> importAndList(File csv) throws Exception {
        File db = new File(tempFolder.newFolder(), "db");
        new GraphImportRunner(null, csv).run(db);
        GraphServiceImpl imported = new GraphServiceImpl();
        imported.start(db, true);
        try {
            FreeQuery nodes = new FreeQuery();
            imported.advancedSearch("MATCH (n) RETURN n.userAccount AS account, n.userName AS name", nodes);
            FreeQuery relationships = new FreeQuery();
            imported.advancedSearch("MATCH (a)-[r]->(b) RETURN a.userAccount AS from, type(r) AS type, "
                    + "b.userAccount AS to, r.dataSource AS dataSource", relationships);
            List<String> list = new ArrayList<>();
            nodes.rows.forEach(row -> list.add(row.toString()));
            relationships.rows.forEach(row -> list.add(row.toString()));
            Collections.sort(list);
            return list;
        } finally {
            imported.stop();
        }
    }

    /**
     * Evidences added to a case of a previous version, which has its CSVs in
     * another folder: the graph must be the same as the one of evidences added to
     * a case of the current version, where the nodes of the evidences are merged.
     */
    @Test
    public void testAppendToCaseOfPreviousVersion() throws Exception {
        File current = tempFolder.newFolder("current");
        assertFalse(GraphTask.copyLegacyCsvs(current));
        writeFirstEvidence(new File(current, GraphTask.CSVS_PATH), true);
        assertFalse(GraphTask.copyLegacyCsvs(current));
        writeSecondEvidence(new File(current, GraphTask.CSVS_PATH));

        File previous = tempFolder.newFolder("previous");
        File previousCsv = new File(previous, GraphTask.LEGACY_CSVS_PATH);
        writeFirstEvidence(previousCsv, true);
        assertEquals(previousCsv, GraphTask.getCsvDir(previous));
        Set<String> previousFiles = Set.of(previousCsv.list());
        assertTrue(GraphTask.copyLegacyCsvs(previous));
        assertFalse(GraphTask.copyLegacyCsvs(previous));
        assertEquals(new File(previous, GraphTask.CSVS_PATH), GraphTask.getCsvDir(previous));
        writeSecondEvidence(GraphTask.getCsvDir(previous));
        // the CSVs of the previous version are not changed
        assertEquals(previousFiles, Set.of(previousCsv.list()));

        // a processing of the previous version that was interrupted and is continued
        File interrupted = tempFolder.newFolder("interrupted");
        writeFirstEvidence(new File(interrupted, GraphTask.LEGACY_CSVS_PATH), false);
        assertTrue(GraphTask.copyLegacyCsvs(interrupted));
        writeSecondEvidence(GraphTask.getCsvDir(interrupted));

        List<String> expected = List.of( //
                "{account=111;222, name=Contact in evidence 1;Contact in evidence 2}", //
                "{account=owner1, name=Owner 1}", //
                "{account=owner2, name=Owner 2}", //
                "{from=owner1, type=message, to=111;222, dataSource=" + EVIDENCE_1 + "}", //
                "{from=owner2, type=contact, to=111;222, dataSource=" + EVIDENCE_2 + "}", //
                "{from=owner2, type=message, to=111;222, dataSource=" + EVIDENCE_2 + "}");
        assertEquals(expected, importAndList(GraphTask.getCsvDir(current)));
        assertEquals(expected, importAndList(GraphTask.getCsvDir(previous)));
        assertEquals(expected, importAndList(GraphTask.getCsvDir(interrupted)));

        // the first evidence alone, as it is still in the CSVs of the previous version
        assertEquals(List.of( //
                "{account=111;222, name=Contact in evidence 1}", //
                "{account=owner1, name=Owner 1}", //
                "{from=owner1, type=message, to=111;222, dataSource=" + EVIDENCE_1 + "}"),
                importAndList(previousCsv));
    }

    private static final List<String> FIRST_EVIDENCE = List.of( //
            "{account=111;222, name=Contact in evidence 1}", //
            "{account=owner1, name=Owner 1}", //
            "{from=owner1, type=message, to=111;222, dataSource=" + EVIDENCE_1 + "}");

    private static final List<String> BOTH_EVIDENCES = List.of( //
            "{account=111;222, name=Contact in evidence 1;Contact in evidence 2}", //
            "{account=owner1, name=Owner 1}", //
            "{account=owner2, name=Owner 2}", //
            "{from=owner1, type=message, to=111;222, dataSource=" + EVIDENCE_1 + "}", //
            "{from=owner2, type=contact, to=111;222, dataSource=" + EVIDENCE_2 + "}", //
            "{from=owner2, type=message, to=111;222, dataSource=" + EVIDENCE_2 + "}");

    /**
     * --restart discards the last processing only: the evidences added to the case
     * before it stay in the graph, and the ones processed again are not duplicated.
     */
    @Test
    public void testRestartKeepsEvidencesAddedBefore() throws Exception {
        // the second evidence is added with --append, interrupted, continued and then restarted
        File appended = tempFolder.newFolder("appended");
        File csv = new File(appended, GraphTask.CSVS_PATH);
        assertTrue(GraphTask.prepareCsvs(appended, false, false, true, true));
        writeFirstEvidence(csv, true);
        assertTrue(GraphTask.prepareCsvs(appended, false, false, false, true));
        writeSecondEvidence(csv, false);
        assertTrue(GraphTask.prepareCsvs(appended, false, true, false, true));
        writeSecondEvidence(csv, false);
        assertTrue(GraphTask.prepareCsvs(appended, true, false, false, true));
        writeSecondEvidence(csv);
        assertEquals(BOTH_EVIDENCES, importAndList(csv));

        // a processing that finished can be restarted too
        assertTrue(GraphTask.prepareCsvs(appended, true, false, false, true));
        writeSecondEvidence(csv);
        assertEquals(BOTH_EVIDENCES, importAndList(csv));

        // and restarted with the graph disabled: the evidence processed again leaves the graph
        assertTrue(GraphTask.prepareCsvs(appended, true, false, false, false));
        assertEquals(FIRST_EVIDENCE, importAndList(csv));

        // an evidence added with the graph disabled does not change what the next --restart brings back
        assertTrue(GraphTask.prepareCsvs(appended, false, false, false, true));
        writeSecondEvidence(csv);
        assertTrue(GraphTask.prepareCsvs(appended, false, false, false, false));
        assertTrue(GraphTask.prepareCsvs(appended, true, false, false, true));
        assertEquals(BOTH_EVIDENCES, importAndList(csv));

        // the first processing of a case is interrupted and restarted
        File first = tempFolder.newFolder("first");
        csv = new File(first, GraphTask.CSVS_PATH);
        assertTrue(GraphTask.prepareCsvs(first, false, false, true, true));
        writeFirstEvidence(csv, false);
        assertTrue(GraphTask.prepareCsvs(first, true, false, true, true));
        writeFirstEvidence(csv, true);
        assertEquals(FIRST_EVIDENCE, importAndList(csv));

        // the evidence is added to a case of a previous version, which has its CSVs in another folder
        File previous = tempFolder.newFolder("previousVersion");
        csv = new File(previous, GraphTask.CSVS_PATH);
        writeFirstEvidence(new File(previous, GraphTask.LEGACY_CSVS_PATH), true);
        assertTrue(GraphTask.prepareCsvs(previous, false, false, false, true));
        writeSecondEvidence(csv, false);
        assertTrue(GraphTask.prepareCsvs(previous, true, false, false, true));
        writeSecondEvidence(csv);
        assertEquals(BOTH_EVIDENCES, importAndList(csv));

        // a case without graph gets no graph folder when the graph is disabled
        File disabled = tempFolder.newFolder("disabled");
        assertTrue(GraphTask.prepareCsvs(disabled, false, false, true, false));
        assertTrue(GraphTask.prepareCsvs(disabled, true, false, true, false));
        assertFalse(new File(disabled, GraphTask.DB_HOME_DIR).exists());
    }

    /**
     * A processing started by a version that did not keep the CSVs to restart from.
     */
    @Test
    public void testRestartProcessingOfPreviousVersion() throws Exception {
        // the only processing of the case: all its CSVs are discarded
        File single = tempFolder.newFolder("single");
        File csv = new File(single, GraphTask.CSVS_PATH);
        writeFirstEvidence(csv, false);
        assertTrue(GraphTask.prepareCsvs(single, true, false, true, true));
        writeFirstEvidence(csv, true);
        assertEquals(FIRST_EVIDENCE, importAndList(csv));

        // the same with the CSVs in the folder of the versions that used neo4j
        File legacy = tempFolder.newFolder("legacy");
        csv = new File(legacy, GraphTask.CSVS_PATH);
        writeFirstEvidence(new File(legacy, GraphTask.LEGACY_CSVS_PATH), false);
        assertTrue(GraphTask.prepareCsvs(legacy, true, false, true, true));
        writeFirstEvidence(csv, true);
        assertEquals(FIRST_EVIDENCE, importAndList(csv));

        // an evidence added to a case: the CSVs can not be separated, nothing is discarded
        File appended = tempFolder.newFolder("appendedBefore");
        csv = new File(appended, GraphTask.CSVS_PATH);
        writeFirstEvidence(csv, true);
        writeSecondEvidence(csv, false);
        Set<String> files = Set.of(csv.list());
        assertFalse(GraphTask.prepareCsvs(appended, true, false, false, true));
        assertEquals(files, Set.of(csv.list()));
        // but the next processing can be restarted
        writeSecondEvidence(csv);
        List<String> duplicated = importAndList(csv);
        assertEquals(BOTH_EVIDENCES.size() + 2, duplicated.size());
        assertTrue(GraphTask.prepareCsvs(appended, false, false, false, true));
        writeSecondEvidence(csv, false);
        assertTrue(GraphTask.prepareCsvs(appended, true, false, false, true));
        assertEquals(duplicated, importAndList(csv));
    }

    @Test
    public void testImportMissingNodeFails() throws Exception {
        File csv = tempFolder.newFolder("bad");
        try (GraphFileWriter writer = new GraphFileWriter(csv, null)) {
            writer.writeNode(PERSON, ACCOUNT, "alice");
            writeRelationship(writer, "alice", "nobody", "message", 1, EVIDENCE_1);
        }
        assertThrows(java.io.IOException.class,
                () -> new GraphImportRunner(null, csv).run(new File(tempFolder.getRoot(), "bad-db")));
    }

    @Test
    public void failedGenerationDoesNotPublishPartialGraphAndCanBeRetried() throws Exception {
        File csv = tempFolder.newFolder("invalid");
        try (GraphFileWriter writer = new GraphFileWriter(csv, null)) {
            writer.writeNode(PERSON, ACCOUNT, "alice");
            writer.writeNode(PERSON, ACCOUNT, "bob");
            writeRelationship(writer, "alice", "bob", "message", 1, EVIDENCE_1);
            writeRelationship(writer, "alice", "missing", "message", 2, EVIDENCE_1);
        }
        File target = new File(tempFolder.getRoot(), "graph/db");
        File valid = new File(tempFolder.getRoot(), "case1");
        class TestGenerator extends GraphGenerator {
            boolean failPostProcessing = true;

            @Override
            void runPostImportOps(File db) throws java.io.IOException {
                assertFalse(target.exists());
                assertTrue(db.isDirectory());
                if (failPostProcessing) {
                    throw new java.io.IOException("Post-processing failed");
                }
            }

        }
        TestGenerator generator = new TestGenerator();
        assertThrows(java.io.IOException.class, () -> generator.generate(target, csv));
        assertFalse(target.exists());
        assertThrows(java.io.IOException.class, () -> generator.generate(target, valid));
        assertFalse(target.exists());
        generator.failPostProcessing = false;
        // left by an import that did not end, like when the process is killed
        File leftover = new File(target.getParentFile(), GraphGenerator.STAGING_PREFIX + "leftover/db");
        assertTrue(leftover.mkdirs());
        assertTrue(new File(leftover, "file").createNewFile());
        assertTrue(new File(leftover.getParentFile(), GraphGenerator.STAGING_LOCK).createNewFile());
        // of a generation that is running: its lock is taken
        File active = new File(target.getParentFile(), GraphGenerator.STAGING_PREFIX + "active");
        assertTrue(active.mkdirs());
        try (java.nio.channels.FileChannel channel = java.nio.channels.FileChannel.open(
                new File(active, GraphGenerator.STAGING_LOCK).toPath(), java.nio.file.StandardOpenOption.CREATE,
                java.nio.file.StandardOpenOption.WRITE); java.nio.channels.FileLock lock = channel.lock()) {
            assertTrue(generator.generate(target, valid));
            assertEquals(java.util.Set.of(target.getName(), active.getName()),
                    java.util.Set.of(target.getParentFile().list()));
        }
        assertThrows(java.io.IOException.class, () -> generator.generate(target, valid));
        service.stop();
        service.start(target, true);
        assertEquals(1, service.search(PERSON, Map.of(ACCOUNT, "alice")).size());
    }

    @Test
    public void cancelledGenerationLeavesNothingAndCanBeRetried() throws Exception {
        File target = new File(tempFolder.getRoot(), "cancelled/db");
        File valid = new File(tempFolder.getRoot(), "case1");
        class TestGenerator extends GraphGenerator {
            @Override
            void runPostImportOps(File db) {
            }
        }

        GraphGenerator before = new TestGenerator();
        before.cancel();
        assertFalse(before.generate(target, valid));
        assertEquals(0, target.getParentFile().list().length);

        // cancelled when the import starts
        GraphGenerator during = new TestGenerator();
        List<String> lines = new ArrayList<>();
        assertFalse(during.generate(line -> {
            lines.add(line);
            during.cancel();
        }, target, valid));
        assertEquals("Graph import cancelled.", lines.get(lines.size() - 1));
        assertEquals(0, target.getParentFile().list().length);

        assertTrue(new TestGenerator().generate(target, valid));
        assertEquals(List.of(target.getName()), List.of(target.getParentFile().list()));

        // the files of the database have the permissions of any file created here
        java.nio.file.Path sample = tempFolder.newFile().toPath();
        if (java.nio.file.Files.getFileAttributeView(sample,
                java.nio.file.attribute.PosixFileAttributeView.class) != null) {
            for (File file : target.listFiles(File::isFile)) {
                assertEquals(file.getName(), java.nio.file.Files.getPosixFilePermissions(sample),
                        java.nio.file.Files.getPosixFilePermissions(file.toPath()));
            }
        }
    }

    @Test
    public void testImportFromFolderThatCannotBeListedFails() {
        File db = new File(tempFolder.getRoot(), "missing-input-db");
        File missing = new File(tempFolder.getRoot(), "missing");
        java.io.IOException e = assertThrows(java.io.IOException.class,
                () -> new GraphImportRunner(null, new File(tempFolder.getRoot(), "case1"), missing).run(db));
        assertTrue(e.getMessage(), e.getMessage().contains(missing.getAbsolutePath()));
        // found before the database is created
        assertFalse(db.exists());
    }

    @Test
    public void testImportIntoExistingDatabaseFails() {
        assertThrows(java.io.IOException.class, () -> new GraphImportRunner(null).run(dbDir));
    }

}
