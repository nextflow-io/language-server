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

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import nextflow.lang.types.MethodDecl;
import nextflow.lang.types.ParamDecl;
import nextflow.lang.types.Stdlib;
import nextflow.lang.types.Type;
import nextflow.lang.types.TypeDecl;
import nextflow.script.types.Duration;
import nextflow.script.types.MemoryUnit;
import nextflow.script.types.shim.Closure;

import static nextflow.lsp.spec.ConfigSpecFactory.asString;

/**
 * Load script definitions from plugin specs, as nf-lang methods.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
public class ScriptSpecFactory {

    private static final Stdlib STDLIB = Stdlib.standard();

    // the owner of every plugin definition, which labels do not show
    private static final TypeDecl OWNER = TypeDecl.ofScript("plugin");

    /**
     * Get the definitions of the given type (`Factory`, `Function`,
     * `Operator`) of a plugin spec.
     *
     * @param definitions
     * @param type
     */
    public static List<MethodDecl> fromDefinitions(JsonArray definitions, String type) {
        var result = new ArrayList<MethodDecl>();
        for( var el : definitions ) {
            var node = el.getAsJsonObject();
            if( type.equals(asString(node.get("type"))) )
                result.add(fromMethod(node.getAsJsonObject("spec"), "Operator".equals(type)));
        }
        return result;
    }

    private static MethodDecl fromMethod(JsonObject spec, boolean operator) {
        var name = asString(spec.get("name"));
        var description = asString(spec.get("description"));
        var returnType = fromType(spec.get("returnType"));
        var parameters = fromParameters(spec.getAsJsonArray("parameters"));
        return new MethodDecl(OWNER, name, List.of(), parameters, returnType, description, operator, false, false);
    }

    private static List<ParamDecl> fromParameters(JsonArray parameters) {
        var result = new ArrayList<ParamDecl>();
        for( var el : parameters ) {
            var param = el.getAsJsonObject();
            result.add(new ParamDecl(asString(param.get("name")), fromType(param.get("type"))));
        }
        return result;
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
        Map.entry("Path", Path.class),
        Map.entry("Set", java.util.Set.class),
        Map.entry("String", String.class)
    );

    /**
     * Get the type of a type name or a parameterized type
     * (`{ name, typeArguments }`). Any other type is unknown, so that
     * it is not checked.
     */
    private static Type fromType(JsonElement type) {
        if( type != null && type.isJsonObject() ) {
            var object = type.getAsJsonObject();
            var raw = rawType(asString(object.get("name")));
            var args = new ArrayList<Type>();
            for( var arg : object.getAsJsonArray("typeArguments") )
                args.add(fromType(arg));
            if( raw instanceof Type.ClassType ct )
                return STDLIB.typeOf(ct.decl(), args);
            if( raw instanceof Type.FunctionType && args.size() == 1 )
                return Type.FunctionType.closure(args.get(0));
            return raw;
        }
        var name = asString(type);
        if( name != null )
            return rawType(name);
        throw new IllegalStateException("invalid type in plugin spec: " + type);
    }

    private static Type rawType(String name) {
        var type = STANDARD_TYPES.get(name);
        return type != null ? STDLIB.typeOf(type) : Type.UNKNOWN;
    }

}
