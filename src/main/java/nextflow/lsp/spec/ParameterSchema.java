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
import java.io.StringReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.TypeAdapter;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import nextflow.lang.types.PropertyDecl;
import nextflow.lang.types.Stdlib;
import nextflow.lang.types.Type;
import nextflow.lang.types.TypeDecl;
import nextflow.script.types.ParamsMap;

import static nextflow.lsp.spec.ConfigSpecFactory.asString;

/**
 * The params declared by the parameter schema of a pipeline
 * (`nextflow_schema.json`), which apply to the entry workflow of a
 * script in the same directory that has no params block.
 *
 * Immutable once created; created on the read pool.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
public final class ParameterSchema {

    public static final String FILE_NAME = "nextflow_schema.json";

    // reads with the leniency of the reader, unlike JsonParser
    private static final TypeAdapter<JsonElement> JSON_ELEMENT = new Gson().getAdapter(JsonElement.class);

    /**
     * A param of the schema.
     *
     * @param name
     * @param type the JSON schema type (`string`, `integer`, ...), or null
     * @param description
     * @param defaultValue the default value as Nextflow source (e.g. `'copy'`), or null
     */
    public record Param(String name, String type, String description, String defaultValue) {}

    private final Map<String,Param> params;

    private final String error;

    private final Type paramsType;

    private ParameterSchema(Map<String,Param> params, String error) {
        this.params = params;
        this.error = error;
        this.paramsType = params.isEmpty() ? null : paramsType(params);
    }

    /**
     * Parse a parameter schema. The params are the properties of the
     * schema and of each of its definitions (`$defs`, `defs` or
     * `definitions`). A schema that is not strictly valid JSON is invalid.
     *
     * @param text
     */
    public static ParameterSchema parse(String text) {
        JsonElement json;
        try {
            json = parseStrict(text);
        }
        catch( IOException | RuntimeException e ) {
            return new ParameterSchema(Map.of(), e.toString());
        }
        var schema = json instanceof JsonObject o ? o : new JsonObject();
        var defs = asObject(schema.has("$defs") ? schema.get("$defs")
            : schema.has("defs") ? schema.get("defs")
            : schema.get("definitions"));

        var definitions = new ArrayList<JsonElement>();
        definitions.add(schema);
        if( defs != null )
            defs.entrySet().forEach(e -> definitions.add(e.getValue()));

        // a later declaration of a name replaces an earlier one
        var params = new LinkedHashMap<String,Param>();
        for( var defn : definitions ) {
            var properties = defn instanceof JsonObject o ? asObject(o.get("properties")) : null;
            if( properties == null )
                continue;
            for( var entry : properties.entrySet() ) {
                var attrs = asObject(entry.getValue());
                if( attrs == null )
                    continue;
                var name = entry.getKey();
                params.put(name, new Param(name, asString(attrs.get("type")), asString(attrs.get("description")), defaultValue(attrs.get("default"))));
            }
        }
        return new ParameterSchema(params, null);
    }

    /**
     * Parse a JSON document strictly: Gson's lenient mode would accept
     * comments, unquoted names and single quotes, which the runtime
     * rejects.
     */
    private static JsonElement parseStrict(String text) throws IOException {
        if( text.isBlank() )
            throw new IllegalArgumentException("empty file");
        var reader = new JsonReader(new StringReader(text));
        reader.setLenient(false);
        var result = JSON_ELEMENT.read(reader);
        if( reader.peek() != JsonToken.END_DOCUMENT )
            throw new IllegalArgumentException("unexpected content after the JSON document");
        return result;
    }

    private static JsonObject asObject(JsonElement el) {
        return el instanceof JsonObject o ? o : null;
    }

    private static String defaultValue(JsonElement el) {
        if( el == null || el.isJsonNull() )
            return null;
        var s = asString(el);
        return s != null ? "'" + s + "'" : el.toString();
    }

    /**
     * The params of the schema, by name, in declaration order.
     */
    public Map<String,Param> params() {
        return params;
    }

    /**
     * Whether the schema could not be parsed, in which case it has no params.
     */
    public boolean isInvalid() {
        return error != null;
    }

    /**
     * The reason why the schema could not be parsed, or null.
     */
    public String error() {
        return error;
    }

    /**
     * The type of `params` with the params of the schema, or null if
     * the schema declares no params.
     */
    public Type paramsType() {
        return paramsType;
    }

    private static Type paramsType(Map<String,Param> params) {
        var stdlib = Stdlib.standard();
        var decl = TypeDecl.ofParams(stdlib.decl(ParamsMap.class), null, (owner) -> {
            var properties = new ArrayList<PropertyDecl>();
            for( var param : params.values() )
                properties.add(new PropertyDecl(owner, param.name(), typeOf(stdlib, param.type()), param.description(), false));
            return new TypeDecl.Members(List.of(), List.of(), properties, List.of(), null);
        });
        return new Type.ClassType(decl);
    }

    private static Type typeOf(Stdlib stdlib, String type) {
        if( "boolean".equals(type) )
            return stdlib.typeOf(Boolean.class);
        if( "integer".equals(type) )
            return stdlib.typeOf(Integer.class);
        if( "number".equals(type) )
            return stdlib.typeOf(Float.class);
        if( "string".equals(type) )
            return stdlib.typeOf(String.class);
        return Type.UNKNOWN;
    }

}
