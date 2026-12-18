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
package nextflow.lsp.engine;

import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import nextflow.config.spec.SpecNode;
import nextflow.lang.analysis.ScriptAnalysis;
import nextflow.lang.ast.Node;
import nextflow.lang.ast.NodeMap;
import nextflow.lang.ast.Nodes;
import nextflow.lang.resolve.ConfigModule;
import nextflow.lang.resolve.Module;
import nextflow.lang.resolve.Resolution;
import nextflow.lang.source.SourceFile;
import nextflow.lang.types.Type;
import nextflow.lang.types.Typing;
import nextflow.lsp.ast.EntryDiagnostic;
import nextflow.lsp.spec.ParameterSchema;
import nextflow.lsp.spec.PluginRef;

/**
 * The build state of a managed file in a project.
 *
 * An input event bumps the input version. A build records the
 * input version it observed, a new build stamp, and the stamps of
 * every file that its includes could resolve to, so that freshness
 * can be verified later without pushing staleness to dependents.
 * Other inputs (`lib/`, parameter schemas and plugin specs) bump
 * the entries that read them.
 *
 * Engine-confined. Mutated only by {@link Project} and {@link Builder}.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
final class FileEntry {

    enum Role {
        /** Part of the project's file set (discovered, or open). */
        WORKSPACE,
        /** Loaded only because a managed file depends on it. */
        DEPENDENCY
    }

    static final long UNBUILT = -1;

    // the stamp of a dependency that has no entry
    static final long MISSING = -1;

    final URI uri;

    final Path path;

    final FileKind kind;

    Role role;

    long inputVersion;

    long builtInputVersion = UNBUILT;

    long stamp;

    // every path that an include of the last build could resolve to,
    // with the stamp of its entry at the time, or MISSING
    Map<URI, Long> depStamps = Map.of();

    // set when an input other than the text changed since the last build
    boolean otherInputChanged;

    // the parsed script, or null
    Module module;

    // the parsed config file, or null
    ConfigModule config;

    // the analysis of the script's build, shared by the scripts of its batch
    ScriptAnalysis analysis;

    Resolution resolution;

    // the types of a typed script without errors, or null
    Typing typing;

    // the text of the last build, which the module also holds
    String builtText;

    List<EntryDiagnostic> diagnostics = List.of();

    // computed on first use
    private NodeMap<Node> parents;

    Integer builtFromVersion;

    Throwable internalError;

    // the parameter schema that applies to the entry workflow of a script, or null
    ParameterSchema schema;

    // the config spec of a config file, with the scopes of its plugins, or null
    SpecNode.Scope spec;

    // the params assigned by a config file, or null
    Type.RecordType params;

    // the plugins declared by a config file
    List<PluginRef> pluginRefs = List.of();

    // the plugins whose specs the last build looked up
    Set<PluginRef> pluginLookups = Set.of();

    FileEntry(URI uri, Path path, FileKind kind, Role role) {
        this.uri = uri;
        this.path = path;
        this.kind = kind;
        this.role = role;
    }

    /**
     * The root node of the last build, or null if it has none.
     */
    Node root() {
        if( module != null )
            return module.root();
        if( config != null )
            return config.root();
        return null;
    }

    /**
     * The source of the last build, or null if it has none.
     */
    SourceFile source() {
        if( module != null )
            return module.source();
        if( config != null )
            return config.source();
        return null;
    }

    /**
     * The parent of every node of the last build, or null if it has
     * no AST.
     */
    NodeMap<Node> parents() {
        var root = root();
        if( root == null )
            return null;
        if( parents == null ) {
            var nodeCount = module != null ? module.root().nodeCount() : config.root().nodeCount();
            parents = Nodes.parents(root, nodeCount);
        }
        return parents;
    }

    /**
     * Release the AST and analysis of the last build.
     */
    void releaseAst() {
        module = null;
        config = null;
        analysis = null;
        resolution = null;
        typing = null;
        parents = null;
        schema = null;
        spec = null;
        params = null;
    }

    /**
     * Whether the entry has been built at least once.
     */
    boolean isBuilt() {
        return builtInputVersion != UNBUILT;
    }

    @Override
    public String toString() {
        return "FileEntry[" + uri + "]";
    }

}
