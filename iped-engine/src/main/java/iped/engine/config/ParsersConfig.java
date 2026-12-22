package iped.engine.config;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream.Filter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.Map;

import org.apache.tika.config.loader.TikaObjectMapperFactory;
import org.apache.tika.serialization.ComponentNameResolver;

import com.fasterxml.jackson.core.json.JsonReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import iped.configuration.Configurable;
import iped.utils.SizeParser;

/**
 * Configuration of the parsers, in the JSON format of Tika. The file of a
 * profile is merged with the default one: the parameters of its parsers are
 * added to the ones of the parser with the same name, or replace them, a parser
 * that is not in the default file is added to the list, and its other sections
 * replace the default ones.
 */
public class ParsersConfig implements Configurable<String> {

    private static final long serialVersionUID = 2L;

    private static final String PARSER_CONFIG = "ParserConfig.json";

    /**
     * File used up to IPED 4.3. Tika 4 does not read it anymore.
     */
    private static final String LEGACY_PARSER_CONFIG = "ParserConfig.xml";

    private static final String PARSERS = "parsers";
    private static final String ENCODING_DETECTORS = "encoding-detectors";

    /**
     * Key understood by IPED only: the entry is removed from the configuration.
     * It allows a profile to turn off a parser of the default configuration.
     */
    public static final String PARSER_DISABLED_KEY = "_disabled";

    // parameter that tells apart the entries of the same parser
    private static final String PARSER_NAME_PARAM = "parserName";

    private static final ObjectMapper MAPPER = JsonMapper.builder().enable(JsonReadFeature.ALLOW_JAVA_COMMENTS).build();

    private String parserConfig;
    private transient Path tmp;

    @Override
    public Filter<Path> getResourceLookupFilter() {
        return new Filter<Path>() {
            @Override
            public boolean accept(Path entry) throws IOException {
                return entry.endsWith(PARSER_CONFIG) || entry.endsWith(LEGACY_PARSER_CONFIG);
            }
        };
    }

    @Override
    public void processConfig(Path resource) throws IOException {
        if (resource.endsWith(LEGACY_PARSER_CONFIG)) {
            throw new IOException(resource + " is not supported anymore: migrate it to " + PARSER_CONFIG
                    + ", using the one of the default profile as reference");
        }
        String content = new String(Files.readAllBytes(resource), StandardCharsets.UTF_8);
        ObjectNode newConfig = read(content, resource.toString());
        if (parserConfig == null) {
            parserConfig = write(newConfig);
        } else {
            ObjectNode currConfig = read(parserConfig, PARSER_CONFIG);
            merge(currConfig, newConfig);
            parserConfig = write(currConfig);
        }
        tmp = null;
    }

    private static ObjectNode read(String json, String source) throws IOException {
        // removes a possible byte order mark
        JsonNode node = MAPPER.readTree(json.replaceFirst("^﻿", ""));
        if (!(node instanceof ObjectNode)) {
            throw new IOException("Invalid parsers configuration: " + source);
        }
        return (ObjectNode) node;
    }

    private static String write(JsonNode node) throws IOException {
        return MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(node);
    }

    private static void merge(ObjectNode currConfig, ObjectNode newConfig) {
        for (Map.Entry<String, JsonNode> section : newConfig.properties()) {
            JsonNode currSection = currConfig.get(section.getKey());
            if (section.getKey().equals(PARSERS) && currSection instanceof ArrayNode
                    && section.getValue() instanceof ArrayNode) {
                mergeParsers((ArrayNode) currSection, (ArrayNode) section.getValue());
            } else {
                currConfig.set(section.getKey(), section.getValue());
            }
        }
    }

    private static void mergeParsers(ArrayNode currParsers, ArrayNode newParsers) {
        for (JsonNode newParser : newParsers) {
            String newKey = buildParserKey(newParser);
            boolean replaced = false;
            for (int i = 0; i < currParsers.size() && !replaced; i++) {
                if (newKey != null && newKey.equals(buildParserKey(currParsers.get(i)))) {
                    currParsers.set(i, mergeParameters(currParsers.get(i), newParser));
                    replaced = true;
                }
            }
            if (!replaced) {
                currParsers.add(newParser);
            }
        }
    }

    /**
     * Merges the parameters of two entries of the same parser: the ones of the new
     * entry are added to the current ones or replace them, and a null value removes
     * the parameter.
     */
    private static JsonNode mergeParameters(JsonNode currParser, JsonNode newParser) {
        if (!currParser.isObject() || !newParser.isObject()) {
            // an entry that is only the name of the parser has no parameters
            return newParser;
        }
        String name = newParser.fieldNames().next();
        JsonNode currParams = currParser.get(name);
        JsonNode newParams = newParser.get(name);
        if (!(currParams instanceof ObjectNode) || !(newParams instanceof ObjectNode)) {
            return newParser;
        }
        ObjectNode merged = ((ObjectNode) currParams).deepCopy();
        for (Map.Entry<String, JsonNode> param : newParams.properties()) {
            if (param.getValue().isNull()) {
                merged.remove(param.getKey());
            } else {
                merged.set(param.getKey(), param.getValue());
            }
        }
        ObjectNode entry = MAPPER.createObjectNode();
        entry.set(name, merged);
        return entry;
    }

    /**
     * @return the name of the parser of the entry, followed by its 'parserName'
     *         parameter if it has one
     */
    private static String buildParserKey(JsonNode entry) {
        if (entry.isTextual()) {
            return entry.asText();
        }
        if (!entry.isObject() || entry.size() != 1) {
            return null;
        }
        Map.Entry<String, JsonNode> parser = entry.properties().iterator().next();
        JsonNode parserName = parser.getValue().get(PARSER_NAME_PARAM);
        return parser.getKey() + (parserName != null ? ":" + parserName.asText().trim() : "");
    }

    @Override
    public String getConfiguration() {
        return parserConfig;
    }

    @Override
    public void setConfiguration(String config) {
        parserConfig = config;
        tmp = null;
    }

    /**
     * @return the configuration as Tika must read it: without the entries marked
     *         as disabled and with the size suffixes of the numeric parameters
     *         converted
     */
    String getTikaConfiguration() throws IOException {
        if (parserConfig == null) {
            throw new IOException(PARSER_CONFIG + " not found in the configuration folders");
        }
        ObjectNode config = read(parserConfig, PARSER_CONFIG);
        for (String section : new String[] { PARSERS, ENCODING_DETECTORS }) {
            if (!(config.get(section) instanceof ArrayNode)) {
                continue;
            }
            for (Iterator<JsonNode> it = config.get(section).iterator(); it.hasNext();) {
                JsonNode entry = it.next();
                if (!entry.isObject() || entry.size() != 1) {
                    continue;
                }
                Map.Entry<String, JsonNode> component = entry.properties().iterator().next();
                if (!(component.getValue() instanceof ObjectNode)) {
                    continue;
                }
                ObjectNode params = (ObjectNode) component.getValue();
                JsonNode disabled = params.remove(PARSER_DISABLED_KEY);
                if (disabled != null && disabled.asBoolean()) {
                    it.remove();
                } else {
                    processSizeSuffixes(component.getKey(), params);
                }
            }
        }
        return write(config);
    }

    public synchronized File getTmpConfigFile() {
        if (tmp == null) {
            try {
                tmp = Files.createTempFile("parser-config", ".json");
                Files.write(tmp, getTikaConfiguration().getBytes(StandardCharsets.UTF_8));
                tmp.toFile().deleteOnExit();
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }
        return tmp.toFile();
    }

    /**
     * Converts the values with size suffixes, like "10M", of the parameters that
     * have a numeric setter in the class of the component.
     */
    private static void processSizeSuffixes(String componentName, ObjectNode params) {
        Class<?> clazz = null;
        for (Map.Entry<String, JsonNode> param : params.properties()) {
            if (!param.getValue().isTextual() || param.getKey().startsWith("_")) {
                continue;
            }
            if (clazz == null) {
                try {
                    // loads the indexes of the registered components
                    TikaObjectMapperFactory.getMapper();
                    clazz = ComponentNameResolver.resolveClass(componentName, ParsersConfig.class.getClassLoader());
                } catch (ClassNotFoundException | RuntimeException e) {
                    // unknown component, it is reported by Tika when the file is loaded
                    return;
                }
            }
            Class<?> type = getSetterType(clazz, param.getKey());
            try {
                if (type == int.class || type == Integer.class) {
                    params.put(param.getKey(), SizeParser.parseInt(param.getValue().asText()));
                } else if (type == long.class || type == Long.class) {
                    params.put(param.getKey(), SizeParser.parseLong(param.getValue().asText()));
                }
            } catch (RuntimeException e) {
                // If any exception happens, just leave as it is.
            }
        }
    }

    private static Class<?> getSetterType(Class<?> clazz, String param) {
        String setter = "set" + Character.toUpperCase(param.charAt(0)) + param.substring(1);
        Class<?> type = null;
        for (Method method : clazz.getMethods()) {
            if (method.getName().equals(setter) && method.getParameterCount() == 1) {
                Class<?> paramType = method.getParameterTypes()[0];
                // an overloaded setter may also take a String: the numeric one is preferred
                if (paramType == int.class || paramType == Integer.class || paramType == long.class || paramType == Long.class) {
                    return paramType;
                }
                if (type == null) {
                    type = paramType;
                }
            }
        }
        return type;
    }

}
