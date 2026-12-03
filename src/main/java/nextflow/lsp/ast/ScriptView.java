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
package nextflow.lsp.ast;

import java.net.URI;
import java.nio.file.Path;
import java.util.List;

import nextflow.lang.analysis.ScriptAnalysis;
import nextflow.lang.ast.Decl;
import nextflow.lang.ast.ScriptFile;
import nextflow.lang.resolve.Module;
import nextflow.lang.types.Typing;
import nextflow.lsp.spec.ParameterSchema;

/**
 * Read-only view of the built scripts of a project.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
public interface ScriptView extends AstView {

    /**
     * Get the project directory, or null for files outside of
     * every workspace folder.
     */
    Path getProjectDir();

    /**
     * Get the parsed script, or null if the script is unknown.
     *
     * @param uri
     */
    Module getModule(URI uri);

    /**
     * Get the AST of a script, or null if the script is unknown.
     *
     * @param uri
     */
    ScriptFile getScriptFile(URI uri);

    /**
     * Get the types of a typed script without errors, or null.
     *
     * @param uri
     */
    Typing getTyping(URI uri);

    /**
     * Get the analysis that a script was built with, for on-demand
     * queries (such as the type of an expression), or null if the
     * script is unknown or its analysis failed. Query it only for a
     * fresh script: a stale script may refer to superseded scripts.
     *
     * @param uri
     */
    ScriptAnalysis getAnalysis(URI uri);

    /**
     * Get the parameter schema that applies to the entry workflow of a
     * script, or null if there is none.
     *
     * @param uri
     */
    ParameterSchema getParameterSchema(URI uri);

    /**
     * Get the includes of a script.
     *
     * @param uri
     */
    List<Decl.Include> getIncludes(URI uri);

    /**
     * Get the declarations of a given type in every script.
     *
     * @param type
     */
    <T extends Decl> List<Located<T>> getDeclarations(Class<T> type);

    /**
     * Get the declarations of a given type in a script.
     *
     * @param uri
     * @param type
     */
    <T extends Decl> List<T> getDeclarations(URI uri, Class<T> type);

}
