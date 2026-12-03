/*
 * Copyright 2024-2026, Seqera Labs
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
import java.util.Objects;

import nextflow.lang.ast.Node;

/**
 * A node with the file that contains it. Node ids are unique only
 * within a file, so a node that leaves its file carries the file.
 *
 * Compared by the URI and the identity of the node, since nodes are
 * records whose equality is deep.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
public record Located<T extends Node>(URI uri, T node) {

    @Override
    public boolean equals(Object other) {
        return other instanceof Located<?> l && uri.equals(l.uri) && node == l.node;
    }

    @Override
    public int hashCode() {
        return Objects.hash(uri, System.identityHashCode(node));
    }

    @Override
    public String toString() {
        return "Located[" + uri + ", " + node.getClass().getSimpleName() + "@" + node.span() + "]";
    }

}
