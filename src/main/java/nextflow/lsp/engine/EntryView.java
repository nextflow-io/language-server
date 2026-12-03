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
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import nextflow.lang.ast.ConfigFile;
import nextflow.lang.ast.Expr;
import nextflow.lang.ast.Node;
import nextflow.lang.ast.NodeMap;
import nextflow.lang.ast.Nodes;
import nextflow.lang.ast.ScriptFile;
import nextflow.lang.resolve.Resolution;
import nextflow.lang.source.Comment;
import nextflow.lang.source.SourceFile;
import nextflow.lsp.ast.AstView;
import nextflow.lsp.ast.EntryDiagnostic;
import nextflow.lsp.util.LanguageServerUtils;
import org.eclipse.lsp4j.Position;

/**
 * View of the built entries of one kind in a project.
 *
 * The state of the engine doesn't change during a request body, so
 * the entries are collected once, on first use.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
abstract class EntryView implements AstView {

    protected final Engine engine;

    protected final Project project;

    private final FileKind kind;

    private Map<URI, FileEntry> entries;

    EntryView(Engine engine, Project project, FileKind kind) {
        this.engine = engine;
        this.project = project;
        this.kind = kind;
    }

    /**
     * Get the built entries of this kind, sorted by URI.
     */
    protected Map<URI, FileEntry> entries() {
        engine.checkEngineThread();
        if( entries == null ) {
            var result = new LinkedHashMap<URI, FileEntry>();
            for( var entry : project.builtEntries(kind) )
                result.put(entry.uri, entry);
            entries = Collections.unmodifiableMap(result);
        }
        return entries;
    }

    /**
     * Get the entry of a file, or null if it is unknown.
     *
     * @param uri
     */
    protected FileEntry entry(URI uri) {
        var entries = entries();
        if( uri == null )
            return null;
        var result = entries.get(uri);
        if( result != null )
            return result;
        return Uris.canonical(uri).map(entries::get).orElse(null);
    }

    @Override
    public Set<URI> getUris() {
        return entries().keySet();
    }

    @Override
    public boolean hasAST(URI uri) {
        return entry(uri) != null;
    }

    @Override
    public SourceFile getSource(URI uri) {
        var entry = entry(uri);
        return entry != null ? entry.source() : null;
    }

    @Override
    public Node getRoot(URI uri) {
        var entry = entry(uri);
        return entry != null ? entry.root() : null;
    }

    @Override
    public Resolution getResolution(URI uri) {
        var entry = entry(uri);
        return entry != null ? entry.resolution : null;
    }

    @Override
    public boolean hasErrors(URI uri) {
        var entry = entry(uri);
        return entry != null && (entry.internalError != null || entry.diagnostics.stream().anyMatch(EntryDiagnostic::isError));
    }

    @Override
    public boolean hasSyntaxErrors(URI uri) {
        return getDiagnostics(uri).stream().anyMatch(EntryDiagnostic::syntax);
    }

    @Override
    public List<EntryDiagnostic> getDiagnostics(URI uri) {
        var entry = entry(uri);
        return entry != null ? entry.diagnostics : List.of();
    }

    @Override
    public NodeMap<Node> getParents(URI uri) {
        var entry = entry(uri);
        return entry != null ? entry.parents() : null;
    }

    @Override
    public Node getParent(URI uri, Node node) {
        var parents = getParents(uri);
        return parents != null && node != null ? parents.get(node) : null;
    }

    @Override
    public Node getNodeAtPosition(URI uri, Position position) {
        var entry = entry(uri);
        if( entry == null )
            return null;
        var offset = LanguageServerUtils.toOffset(entry.source(), position);
        var result = nodeAt(entry.root(), offset);
        // the `$` of an interpolated variable (`"$x"`) refers to the variable
        var text = entry.source().text();
        if( result instanceof Expr.InterpStr && offset < text.length() && text.charAt(offset) == '$' ) {
            var next = nodeAt(entry.root(), offset + 1);
            if( next instanceof Expr.Ident )
                result = next;
        }
        return result;
    }

    /**
     * Get the innermost node whose span contains an offset, including
     * its end. Of two adjacent nodes that contain the offset, the one
     * that starts later is chosen, so that `a.|b` is in `b`.
     *
     * @param root
     * @param offset
     */
    static Node nodeAt(Node root, int offset) {
        if( !contains(root, offset) )
            return null;
        var current = root;
        while( true ) {
            var best = new Node[1];
            Nodes.forEachChild(current, (child) -> {
                if( child != null && contains(child, offset) && (best[0] == null || child.span().start() >= best[0].span().start()) )
                    best[0] = child;
            });
            if( best[0] == null )
                return current;
            current = best[0];
        }
    }

    private static boolean contains(Node node, int offset) {
        var span = node.span();
        return span != null && !span.isNone() && span.start() <= offset && offset <= span.end();
    }

    @Override
    public List<Node> getNodesAtPosition(URI uri, Position position) {
        var result = new ArrayList<Node>();
        var parents = getParents(uri);
        var current = getNodeAtPosition(uri, position);
        while( current != null ) {
            result.add(current);
            current = parents.get(current);
        }
        return result;
    }

    @Override
    public boolean isCommentPosition(URI uri, Position position) {
        var entry = entry(uri);
        if( entry == null )
            return false;
        var offset = LanguageServerUtils.toOffset(entry.source(), position);
        for( var comment : comments(entry.root()) ) {
            if( comment.span().start() <= offset && offset <= comment.span().end() )
                return true;
        }
        return false;
    }

    private static List<Comment> comments(Node root) {
        if( root instanceof ScriptFile sf )
            return sf.comments();
        if( root instanceof ConfigFile cf )
            return cf.comments();
        return List.of();
    }

}
