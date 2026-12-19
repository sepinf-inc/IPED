package iped.app.graph;

import java.awt.Point;
import java.awt.geom.Point2D;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.kharon.Node;

import iped.engine.graph.GraphConfiguration;
import iped.engine.graph.GraphNode;
import iped.properties.BasicProps;
import iped.properties.ExtraProperties;

public class GraphModel {

    private double angleInRadians = Math.PI / 8d;
    private double distanceMultiplier = 3d;
    private double distanceStep = 0.2d;
    private double angleStep = Math.PI / 32d;

    private List<String> knownTypes = Arrays.asList(GraphConfiguration.DOCUMENT_LABEL, GraphConfiguration.PERSON_LABEL,
            GraphConfiguration.ORGANIZATION_LABEL, GraphConfiguration.CAR_LABEL, GraphConfiguration.EMAIL_LABEL,
            GraphConfiguration.PHONE_LABEL, GraphConfiguration.DATASOURCE_LABEL,
            GraphConfiguration.CONTACT_GROUP_LABEL);

    public Node convert(GraphNode graphNode) {
        Node node = new Node(graphNode.getId());

        String[] fieldNames = getDefaultFieldNames(graphNode);
        String type = getFullType(graphNode);
        node.setType(type);
        String label = getLabel(graphNode, fieldNames);
        node.setLabel(label);

        int dynSize = (int) (2 * Math.ceil(Math.log(graphNode.getDegree() + 1)));

        if (type.contains(GraphConfiguration.DATASOURCE_LABEL)) {
            node.setSize(20 + dynSize);
        } else if (type.equals(GraphConfiguration.CONTACT_GROUP_LABEL)) {
            node.setSize(25 + dynSize);
        } else {
            node.setSize(20 + dynSize);
        }

        return node;
    }

    private String getFullType(GraphNode graphNode) {
        return new HashSet<>(graphNode.getLabels()).stream().sorted().collect(Collectors.joining(","));
    }

    public String getType(GraphNode graphNode) {
        Set<String> labels = new HashSet<>();
        String type = null;
        for (String label : graphNode.getLabels()) {
            type = label;
            labels.add(type);
        }

        for (String knownType : knownTypes) {
            if (labels.contains(knownType)) {
                return knownType;
            }
        }

        return type;
    }

    public String[] getDefaultFieldNames(GraphNode graphNode) {
        // TODO Move to configuration file
        String type = getType(graphNode);
        if (type.contains(GraphConfiguration.DATASOURCE_LABEL)) {
            return new String[] { BasicProps.NAME, BasicProps.EVIDENCE_UUID, "cpf", "cnpj" };
        } else if (type.contains(GraphConfiguration.DOCUMENT_LABEL)) {
            return new String[] { BasicProps.NAME, BasicProps.PATH, BasicProps.HASH };
        } else if (type.contains(GraphConfiguration.PERSON_LABEL)) {
            return new String[] { ExtraProperties.USER_NAME, ExtraProperties.USER_EMAIL, ExtraProperties.USER_PHONE,
                    ExtraProperties.USER_ACCOUNT, "cpf", "titulo_eleitor", "cnh", "pispasep" };
        } else if (type.contains(GraphConfiguration.ORGANIZATION_LABEL)) {
            return new String[] { "cnpj" };
        } else if (type.equals(GraphConfiguration.CAR_LABEL)) {
            return new String[] { "car", "car_license", "placa" };
        } else if (type.equals(GraphConfiguration.EMAIL_LABEL)) {
            return new String[] { ExtraProperties.USER_EMAIL };
        } else if (type.equals(GraphConfiguration.PHONE_LABEL)) {
            return new String[] { ExtraProperties.USER_PHONE };
        } else if (type.equals(GraphConfiguration.CONTACT_GROUP_LABEL)) {
            return new String[] { BasicProps.NAME };
        } else {
            Iterable<String> keys = graphNode.getPropertyKeys();
            List<String> props = new ArrayList<>();

            for (String key : keys) {
                props.add(key);
            }

            Collections.sort(props);
            return props.toArray(new String[props.size()]);
        }
    }

    public String getLabel(GraphNode graphNode, String... labels) {
        for (String label : labels) {
            Object value = graphNode.getProperty(label);
            if (value != null) {
                return value.toString();
            }
        }
        return graphNode.getAllProperties().values().iterator().next().toString();
    }

    public Point calculateRelativePosition(Node source, Node newNode, int nodeDegree) {
        double x = source.getX();
        double y = source.getY();

        double angle = nodeDegree * angleInRadians;
        double revolution = Math.floor(angle / (2 * Math.PI));

        double distance = (source.getSize() + newNode.getSize()) * distanceMultiplier;
        distance = distance * (1 + distanceStep * revolution);

        angle = angle + angleStep * revolution;

        double newX = x + distance * Math.cos(angle);
        double newY = y - distance * Math.sin(angle);

        return new Point((int) newX, (int) newY);
    }

    public Point calculateRelativePosition(Node source, Node newNode) {
        int nodeDegree = source.getDegree();
        return calculateRelativePosition(source, newNode, nodeDegree);
    }

    public Point calculateRelativePosition(Node source, Node target, Node newNode, int hop, int length, int degree) {
        double x = source.getX();
        double y = source.getY();

        double x2 = target.getX();
        double y2 = target.getY();

        double newNodeSize = newNode.getSize();

        Point2D.Double point = new Point2D.Double(x, y);
        Point2D.Double point2 = new Point2D.Double(x2, y2);

        double distance = point.distance(point2);
        double distanceInc = hop * distance / length;

        double deltaX = Math.max(point.x, point2.x) - Math.min(point.x, point2.x);

        double incInRad = Math.asin(deltaX / distance);

        double inc = point.y - point2.y;

        double newX = Math.min(point.x, point2.x) + distanceInc * Math.sin(incInRad);
        double newY = Math.min(point.y, point2.y) + distanceInc * Math.cos(incInRad);

        double mod = degree % 2;
        double upOrDown = mod == 0 ? 1 : -1;
        double multiplier = 1 * mod + ((degree - mod) / 2);
        double step = newNodeSize * multiplier * (1 + distanceStep);

        double dx = step * Math.cos(incInRad);
        double dy = step * Math.sin(incInRad);

        if (inc > 0) {
            newX += -1 * upOrDown * dx;
            newY += upOrDown * dy;
        } else {
            newX += upOrDown * dx;
            newY += upOrDown * dy;
        }

        return new Point((int) newX, (int) newY);
    }

    public Point calculateRelativePosition(Node source, Node target, Node newNode) {
        int degree = Math.max(source.getDegree(), target.getDegree());
        return calculateRelativePosition(source, target, newNode, 1, 2, degree);
    }

}
