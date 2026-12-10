package iped.content;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.apache.tika.config.Initializable;
import org.apache.tika.config.JsonConfig;
import org.apache.tika.detect.CompositeEncodingDetector;
import org.apache.tika.detect.EncodingDetector;
import org.apache.tika.exception.TikaConfigException;
import org.apache.tika.mime.MediaType;
import org.apache.tika.mime.MediaTypeRegistry;
import org.apache.tika.parser.AbstractEncodingDetectorParser;
import org.apache.tika.parser.CompositeParser;
import org.apache.tika.parser.Parser;
import org.apache.tika.parser.ParserDecorator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.SAXException;

/**
 * Reads the parsers configuration of IPED (ParserConfig.xml) and creates the
 * parsers and encoding detectors it lists.
 * <p>
 * The file keeps the format of the XML configuration of Tika up to version 3.
 * Tika 4 replaced that configuration by a JSON one, which only accepts
 * components registered by name, so IPED reads its own file. The supported
 * elements are:
 *
 * <pre>
 * &lt;properties&gt;
 *   &lt;parsers&gt;
 *     &lt;parser class="..."&gt;
 *       &lt;mime&gt;...&lt;/mime&gt;
 *       &lt;mime-exclude&gt;...&lt;/mime-exclude&gt;
 *       &lt;params&gt;
 *         &lt;param name="..." type="bool|int|long|float|double|string"&gt;...&lt;/param&gt;
 *       &lt;/params&gt;
 *     &lt;/parser&gt;
 *   &lt;/parsers&gt;
 *   &lt;encodingDetectors&gt;
 *     &lt;encodingDetector class="..."/&gt;
 *   &lt;/encodingDetectors&gt;
 * &lt;/properties&gt;
 * </pre>
 */
class ParsersXmlConfig {

    private static final Logger LOGGER = LoggerFactory.getLogger(ParsersXmlConfig.class);

    /**
     * Classes renamed by Tika, so configuration files written for older versions
     * still load.
     */
    private static final Map<String, String> RENAMED_CLASSES = new HashMap<>();

    /**
     * Parameters removed by Tika, ignored when found in older configuration files.
     */
    private static final Map<String, Set<String>> REMOVED_PARAMS = new HashMap<>();

    static {
        RENAMED_CLASSES.put("org.apache.tika.parser.html.HtmlParser", "org.apache.tika.parser.html.JSoupParser");
        RENAMED_CLASSES.put("org.apache.tika.parser.html.HtmlEncodingDetector",
                "org.apache.tika.detect.html.HtmlEncodingDetector");
        RENAMED_CLASSES.put("org.apache.tika.parser.txt.UniversalEncodingDetector",
                "org.apache.tika.detect.universal.UniversalEncodingDetector");
        RENAMED_CLASSES.put("org.apache.tika.parser.txt.Icu4jEncodingDetector",
                "org.apache.tika.detect.icu4j.Icu4jEncodingDetector");

        // the Ogg parsers are part of Tika since version 4
        for (String name : Arrays.asList("FlacParser", "OggParser", "OpusParser", "SpeexParser", "TheoraParser",
                "VorbisParser")) {
            RENAMED_CLASSES.put("org.gagravarr.tika." + name, "org.apache.tika.parser.ogg." + name);
        }

        // the DOM based extractors were removed in Tika 4, the SAX ones are always used
        REMOVED_PARAMS.put("org.apache.tika.parser.microsoft.ooxml.OOXMLParser",
                new HashSet<>(Arrays.asList("useSAXDocxExtractor", "useSAXPptxExtractor")));
    }

    private static class Param {
        private final String name;
        private final String type;
        private final String value;

        private Param(String name, String type, String value) {
            this.name = name;
            this.type = type;
            this.value = value;
        }
    }

    private Parser parser;
    private EncodingDetector encodingDetector;

    /**
     * @return the composite of all parsers of the file
     */
    Parser getParser() {
        return parser;
    }

    /**
     * @return the encoding detector of the file or null if it has none
     */
    EncodingDetector getEncodingDetector() {
        return encodingDetector;
    }

    static ParsersXmlConfig load(Path file, MediaTypeRegistry registry) throws IOException, TikaConfigException {
        try (InputStream is = Files.newInputStream(file)) {
            return load(is, registry);
        }
    }

    static ParsersXmlConfig load(InputStream is, MediaTypeRegistry registry) throws IOException, TikaConfigException {
        Document doc;
        try {
            DocumentBuilderFactory dbf = DocumentBuilderFactory.newDefaultInstance();
            dbf.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            doc = dbf.newDocumentBuilder().parse(is);
        } catch (ParserConfigurationException | SAXException e) {
            throw new TikaConfigException("Invalid parsers configuration", e);
        }
        Element root = doc.getDocumentElement();

        ParsersXmlConfig config = new ParsersXmlConfig();

        List<EncodingDetector> detectors = new ArrayList<>();
        for (Element group : children(root, "encodingDetectors")) {
            for (Element element : children(group, "encodingDetector")) {
                EncodingDetector detector = create(element, EncodingDetector.class, registry);
                if (detector != null) {
                    detectors.add(detector);
                }
            }
        }
        if (detectors.size() == 1) {
            config.encodingDetector = detectors.get(0);
        } else if (detectors.size() > 1) {
            config.encodingDetector = new CompositeEncodingDetector(detectors);
        }

        List<Parser> parsers = new ArrayList<>();
        for (Element group : children(root, "parsers")) {
            for (Element element : children(group, "parser")) {
                Parser parser = create(element, Parser.class, registry);
                if (parser == null) {
                    continue;
                }
                if (config.encodingDetector != null && parser instanceof AbstractEncodingDetectorParser) {
                    ((AbstractEncodingDetectorParser) parser).setEncodingDetector(config.encodingDetector);
                }
                parsers.add(ParserDecorator.withMimeFilters(parser, mediaTypes(element, "mime"),
                        mediaTypes(element, "mime-exclude")));
            }
        }
        // like in Tika, the last parser listed for a type is the one used
        config.parser = new CompositeParser(registry, parsers);

        return config;
    }

    /**
     * @return the component described by the element or null if its class does not
     *         exist
     */
    private static <T> T create(Element element, Class<T> type, MediaTypeRegistry registry) throws TikaConfigException {
        String className = element.getAttribute("class").trim();
        if (className.isEmpty()) {
            throw new TikaConfigException("Element '" + element.getTagName() + "' without the class attribute");
        }
        String renamed = RENAMED_CLASSES.get(className);
        if (renamed != null) {
            LOGGER.warn("Class {} of the parsers configuration was renamed to {}", className, renamed);
            className = renamed;
        }
        Map<String, Param> params = params(element, className);
        try {
            Class<?> clazz = Class.forName(className, true, ParsersXmlConfig.class.getClassLoader());
            if (!type.isAssignableFrom(clazz)) {
                throw new TikaConfigException(className + " is not a " + type.getSimpleName());
            }
            Object instance = null;
            if (!params.isEmpty()) {
                // components of Tika take their configuration as JSON
                Constructor<?> constructor = constructor(clazz, JsonConfig.class);
                if (constructor != null) {
                    instance = constructor.newInstance(JsonConfig.trusted(toJson(params)));
                    params = new LinkedHashMap<>();
                }
            }
            if (instance == null) {
                Constructor<?> constructor = constructor(clazz, MediaTypeRegistry.class);
                if (constructor != null && CompositeParser.class.isAssignableFrom(clazz)) {
                    instance = constructor.newInstance(registry);
                } else {
                    instance = clazz.getDeclaredConstructor().newInstance();
                }
            }
            // the other ones are configured by their setters
            for (Param param : params.values()) {
                setParam(instance, param);
            }
            if (instance instanceof Initializable) {
                ((Initializable) instance).initialize();
            }
            return type.cast(instance);

        } catch (ClassNotFoundException e) {
            // as Tika did, e.g. the class may belong to an optional library
            LOGGER.warn("Class {} of the parsers configuration was not found and was ignored", className);
            return null;

        } catch (InvocationTargetException e) {
            throw new TikaConfigException("Error creating " + className, e.getCause());
        } catch (ReflectiveOperationException | LinkageError e) {
            throw new TikaConfigException("Error creating " + className, e);
        }
    }

    private static Constructor<?> constructor(Class<?> clazz, Class<?> paramType) {
        try {
            return clazz.getConstructor(paramType);
        } catch (NoSuchMethodException e) {
            return null;
        }
    }

    private static Map<String, Param> params(Element element, String className) throws TikaConfigException {
        Set<String> removed = REMOVED_PARAMS.get(className);
        Map<String, Param> params = new LinkedHashMap<>();
        for (Element group : children(element, "params")) {
            for (Element param : children(group, "param")) {
                String name = param.getAttribute("name").trim();
                if (name.isEmpty()) {
                    throw new TikaConfigException("Parameter without name in " + className);
                }
                if (removed != null && removed.contains(name)) {
                    LOGGER.warn("Parameter {} of {} is not supported anymore and was ignored", name, className);
                    continue;
                }
                params.put(name, new Param(name, param.getAttribute("type").trim(), param.getTextContent().trim()));
            }
        }
        return params;
    }

    private static void setParam(Object instance, Param param) throws TikaConfigException, ReflectiveOperationException {
        String setter = "set" + Character.toUpperCase(param.name.charAt(0)) + param.name.substring(1);
        Method method = null;
        for (Method m : instance.getClass().getMethods()) {
            if (m.getName().equals(setter) && m.getParameterCount() == 1) {
                // prefer the setter of the declared type, if overloaded
                if (method == null || matches(m.getParameterTypes()[0], param.type)) {
                    method = m;
                }
            }
        }
        if (method == null) {
            throw new TikaConfigException(
                    "Parameter '" + param.name + "' is not supported by " + instance.getClass().getName());
        }
        method.invoke(instance, convert(param, method.getParameterTypes()[0], instance.getClass()));
    }

    private static boolean matches(Class<?> paramType, String type) {
        switch (type.toLowerCase()) {
            case "bool":
            case "boolean":
                return paramType == boolean.class || paramType == Boolean.class;
            case "int":
            case "integer":
                return paramType == int.class || paramType == Integer.class;
            case "long":
                return paramType == long.class || paramType == Long.class;
            case "float":
                return paramType == float.class || paramType == Float.class;
            case "double":
                return paramType == double.class || paramType == Double.class;
            default:
                return paramType == String.class;
        }
    }

    private static Object convert(Param param, Class<?> target, Class<?> owner) throws TikaConfigException {
        String value = param.value;
        try {
            if (target == String.class) {
                return value;
            } else if (target == boolean.class || target == Boolean.class) {
                return parseBoolean(value);
            } else if (target == int.class || target == Integer.class) {
                return Integer.valueOf(value);
            } else if (target == long.class || target == Long.class) {
                return Long.valueOf(value);
            } else if (target == float.class || target == Float.class) {
                return Float.valueOf(value);
            } else if (target == double.class || target == Double.class) {
                return Double.valueOf(value);
            }
        } catch (IllegalArgumentException e) {
            throw new TikaConfigException(
                    "Invalid value '" + value + "' of parameter '" + param.name + "' of " + owner.getName(), e);
        }
        throw new TikaConfigException("Parameter '" + param.name + "' of " + owner.getName() + " has the unsupported type "
                + target.getSimpleName());
    }

    private static Boolean parseBoolean(String value) {
        if ("true".equalsIgnoreCase(value)) {
            return Boolean.TRUE;
        } else if ("false".equalsIgnoreCase(value)) {
            return Boolean.FALSE;
        }
        throw new IllegalArgumentException(value);
    }

    private static String toJson(Map<String, Param> params) throws TikaConfigException {
        StringBuilder json = new StringBuilder("{");
        for (Param param : params.values()) {
            if (json.length() > 1) {
                json.append(',');
            }
            json.append(quote(param.name)).append(':');
            switch (param.type.toLowerCase()) {
                case "bool":
                case "boolean":
                    try {
                        json.append(parseBoolean(param.value));
                    } catch (IllegalArgumentException e) {
                        throw new TikaConfigException(
                                "Invalid value '" + param.value + "' of parameter '" + param.name + "'", e);
                    }
                    break;
                case "int":
                case "integer":
                case "long":
                case "float":
                case "double":
                    try {
                        json.append(Double.valueOf(param.value) % 1 == 0 && !param.value.contains(".")
                                ? Long.valueOf(param.value).toString()
                                : Double.valueOf(param.value).toString());
                    } catch (NumberFormatException e) {
                        throw new TikaConfigException(
                                "Invalid value '" + param.value + "' of parameter '" + param.name + "'", e);
                    }
                    break;
                default:
                    json.append(quote(param.value));
            }
        }
        return json.append('}').toString();
    }

    private static String quote(String text) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '"' || c == '\\') {
                sb.append('\\').append(c);
            } else if (c < 0x20) {
                sb.append(String.format("\\u%04x", (int) c));
            } else {
                sb.append(c);
            }
        }
        return sb.append('"').toString();
    }

    private static Set<MediaType> mediaTypes(Element element, String tag) throws TikaConfigException {
        Set<MediaType> types = new HashSet<>();
        for (Element mime : children(element, tag)) {
            MediaType type = MediaType.parse(mime.getTextContent().trim());
            if (type == null) {
                throw new TikaConfigException("Invalid media type: " + mime.getTextContent());
            }
            types.add(type);
        }
        return types;
    }

    private static List<Element> children(Element parent, String tag) {
        List<Element> list = new ArrayList<>();
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element && tag.equals(((Element) node).getTagName())) {
                list.add((Element) node);
            }
        }
        return list;
    }

}
