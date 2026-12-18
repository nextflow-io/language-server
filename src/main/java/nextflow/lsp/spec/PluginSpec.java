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

import java.util.List;
import java.util.Map;

import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import nextflow.config.spec.SpecNode;
import nextflow.lang.types.MethodDecl;

/**
 * The definitions of a plugin release: its config scopes, and its
 * factories, functions and operators as nf-lang methods.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
public record PluginSpec(
    Map<String,SpecNode> configScopes,
    List<MethodDecl> factories,
    List<MethodDecl> functions,
    List<MethodDecl> operators
) {

    /**
     * Create a plugin spec from the contents of a plugin's
     * `spec.json`, or an empty spec if it is null or blank.
     *
     * @param specJson
     * @throws RuntimeException if the spec is not valid
     */
    public static PluginSpec fromJson(String specJson) {
        var definitions = definitions(specJson);
        return new PluginSpec(
            ConfigSpecFactory.fromDefinitions(definitions),
            ScriptSpecFactory.fromDefinitions(definitions, "Factory"),
            ScriptSpecFactory.fromDefinitions(definitions, "Function"),
            ScriptSpecFactory.fromDefinitions(definitions, "Operator")
        );
    }

    private static JsonArray definitions(String specJson) {
        if( specJson == null || specJson.isBlank() )
            return new JsonArray();
        return JsonParser.parseString(specJson).getAsJsonObject().getAsJsonArray("definitions");
    }

}
