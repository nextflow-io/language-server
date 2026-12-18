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
import java.util.List;
import java.util.Set;

import nextflow.lang.ast.Node;
import nextflow.lang.ast.NodeMap;
import nextflow.lang.resolve.Resolution;
import nextflow.lang.source.SourceFile;
import org.eclipse.lsp4j.Position;

/**
 * Read-only view of the built files of one kind in a project.
 *
 * A view shows the latest built state of every file. The files that
 * a request needs are guaranteed to be fresh; other files are as last
 * built, and may refer to superseded nodes of a rebuilt dependency.
 * Nodes are meaningful only with their file (see {@link Located}).
 *
 * Valid only during a request body and only on the engine thread.
 * Every method throws an IllegalStateException otherwise.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
public interface AstView {

    /**
     * Get the URIs of the built files, in sorted order.
     */
    Set<URI> getUris();

    /**
     * Check whether a file was built with an AST.
     *
     * @param uri
     */
    boolean hasAST(URI uri);

    /**
     * Get the source of a file, or null if the file is unknown.
     *
     * @param uri
     */
    SourceFile getSource(URI uri);

    /**
     * Get the root node of a file, or null if the file is unknown.
     *
     * @param uri
     */
    Node getRoot(URI uri);

    /**
     * Get the resolved names of a file, or null if the file is unknown
     * or its analysis failed.
     *
     * @param uri
     */
    Resolution getResolution(URI uri);

    /**
     * Check whether a file has errors, including an internal error
     * while building it.
     *
     * @param uri
     */
    boolean hasErrors(URI uri);

    /**
     * Check whether a file has syntax errors.
     *
     * @param uri
     */
    boolean hasSyntaxErrors(URI uri);

    /**
     * Get the diagnostics of a file, regardless of the error
     * reporting mode.
     *
     * @param uri
     */
    List<EntryDiagnostic> getDiagnostics(URI uri);

    /**
     * Get the parent of every node of a file, or null if the file is
     * unknown.
     *
     * @param uri
     */
    NodeMap<Node> getParents(URI uri);

    /**
     * Get the parent of a node of a file, or null for the root.
     *
     * @param uri
     * @param node
     */
    Node getParent(URI uri, Node node);

    /**
     * Get the innermost node at a given position in a file. A node
     * contains the position at its end, so that `foo|` is in `foo`.
     *
     * @param uri
     * @param position
     */
    Node getNodeAtPosition(URI uri, Position position);

    /**
     * Get the node at a given position in a file and its ancestors,
     * innermost first.
     *
     * @param uri
     * @param position
     */
    List<Node> getNodesAtPosition(URI uri, Position position);

    /**
     * Check whether a position is inside a comment. Comments are not
     * part of the AST, so a position in a comment otherwise resolves
     * to the enclosing declaration.
     *
     * @param uri
     * @param position
     */
    boolean isCommentPosition(URI uri, Position position);

}
