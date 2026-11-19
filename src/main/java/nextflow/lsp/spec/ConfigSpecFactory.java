/*
 * Copyright 2024-2025, Seqera Labs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package nextflow.lsp.spec;

import java.io.IOException;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import nextflow.config.spec.SpecNode;
import nextflow.script.types.Duration;
import nextflow.script.types.MemoryUnit;
import nextflow.script.types.shim.Closure;

/**
 * Load config scopes from core definitions and plugin specs.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
public class ConfigSpecFactory {

    private static Map<String,SpecNode> defaultScopes = null;

    /**
     * Load config scopes from core definitions.
     */
    public static synchronized Map<String,SpecNode> defaultScopes() {
        if( defaultScopes == null ) {
            var scope = SpecNode.ROOT;
            scope.children().putAll(fromCoreDefinitions());
            defaultScopes = scope.children();
        }
        return defaultScopes;
    }

    private static Map<String,SpecNode> fromCoreDefinitions() {
        var classLoader = ConfigSpecFactory.class.getClassLoader();
        try( var resource = classLoader.getResourceAsStream("spec/definitions.json") ) {
            if( resource == null )
                throw new IOException("spec/definitions.json not found");
            var text = new String(resource.readAllBytes(), StandardCharsets.UTF_8);
            return fromChildren(JsonParser.parseString(text).getAsJsonArray());
        }
        catch( IOException e ) {
            System.err.println("Failed to read core definitions: " + e.toString());
            return Collections.emptyMap();
        }
    }

    /**
     * Load config scopes from a plugin spec.
     *
     * @param definitions
     */
    public static Map<String,SpecNode> fromDefinitions(JsonArray definitions) {
        var result = new HashMap<String,SpecNode>();
        for( var el : definitions ) {
            var node = el.getAsJsonObject();
            if( !"ConfigScope".equals(asString(node.get("type"))) )
                continue;
            var spec = node.getAsJsonObject("spec");
            putUnique(result, asString(spec.get("name")), fromScope(spec));
        }
        return Map.copyOf(result);
    }

    private static Map<String,SpecNode> fromChildren(JsonArray children) {
        var result = new HashMap<String,SpecNode>();
        for( var el : children ) {
            var node = el.getAsJsonObject();
            var spec = node.getAsJsonObject("spec");
            putUnique(result, asString(spec.get("name")), fromNode(node));
        }
        return Map.copyOf(result);
    }

    // a duplicate name is invalid, as in Map.ofEntries()
    private static void putUnique(Map<String,SpecNode> map, String name, SpecNode node) {
        if( map.putIfAbsent(name, node) != null )
            throw new IllegalArgumentException("duplicate name in spec: " + name);
    }

    private static SpecNode fromNode(JsonObject node) {
        var type = asString(node.get("type"));
        var spec = node.getAsJsonObject("spec");

        if( "ConfigOption".equals(type) )
            return fromOption(spec);

        if( "ConfigPlaceholderScope".equals(type) )
            return fromPlaceholder(spec);

        if( "ConfigScope".equals(type) )
            return fromScope(spec);

        throw new IllegalStateException();
    }

    private static SpecNode.Option fromOption(JsonObject spec) {
        var description = asString(spec.get("description"));
        var types = new ArrayList<Type>();
        types.add(fromType(spec.get("type")));
        if( spec.has("additionalTypes") ) {
            for( var additionalType : spec.getAsJsonArray("additionalTypes") )
                types.add(fromType(additionalType));
        }
        return new SpecNode.Option(description, types);
    }

    private static SpecNode.Placeholder fromPlaceholder(JsonObject spec) {
        var description = asString(spec.get("description"));
        var placeholderName = asString(spec.get("placeholderName"));
        var scope = fromScope(spec.getAsJsonObject("scope"));
        return new SpecNode.Placeholder(description, placeholderName, scope);
    }

    private static SpecNode.Scope fromScope(JsonObject spec) {
        var description = asString(spec.get("description"));
        var children = fromChildren(spec.getAsJsonArray("children"));
        return new SpecNode.Scope(description, children);
    }

    private static final Map<String,Class<?>> STANDARD_TYPES = Map.ofEntries(
        Map.entry("Boolean", Boolean.class),
        Map.entry("boolean", Boolean.class),
        Map.entry("Closure", Closure.class),
        Map.entry("Duration", Duration.class),
        Map.entry("Float", Float.class),
        Map.entry("float", Float.class),
        Map.entry("Integer", Integer.class),
        Map.entry("int", Integer.class),
        Map.entry("List", List.class),
        Map.entry("Map", Map.class),
        Map.entry("MemoryUnit", MemoryUnit.class),
        Map.entry("Set", Set.class),
        Map.entry("String", String.class)
    );

    private static Type fromType(JsonElement type) {
        if( type != null && type.isJsonObject() ) {
            var object = type.getAsJsonObject();
            var rawType = rawType(asString(object.get("name")));
            var typeArguments = new ArrayList<Type>();
            for( var arg : object.getAsJsonArray("typeArguments") )
                typeArguments.add(fromType(arg));
            return new ParameterizedTypeImpl(rawType, typeArguments.toArray(Type[]::new));
        }
        var name = asString(type);
        if( name != null )
            return rawType(name);
        throw new IllegalStateException();
    }

    private static Class<?> rawType(String name) {
        return STANDARD_TYPES.getOrDefault(name, Object.class);
    }

    /**
     * Get the value of a JSON string, or null if the element is not
     * a string (e.g. `null`).
     *
     * @param el
     */
    static String asString(JsonElement el) {
        return el instanceof JsonPrimitive jp && jp.isString() ? jp.getAsString() : null;
    }

    private record ParameterizedTypeImpl(Type rawType, Type[] typeArguments) implements ParameterizedType {

        @Override
        public Type getOwnerType() { return null; }

        @Override
        public Type getRawType() { return rawType; }

        @Override
        public Type[] getActualTypeArguments() { return typeArguments; }
    }

}
