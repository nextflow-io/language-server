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

import nextflow.lang.ast.Name;
import nextflow.lang.ast.Node;
import nextflow.lang.types.MethodDecl;
import nextflow.lang.types.ParamDecl;
import nextflow.lang.types.PropertyDecl;
import nextflow.lang.types.TypeDecl;

/**
 * What a name refers to, for hover, definition, references and rename.
 * Compared by identity of the declaration, never with {@code equals}.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
public sealed interface Definition {

    /**
     * Check whether two definitions refer to the same declaration.
     *
     * @param a
     * @param b
     */
    static boolean same(Definition a, Definition b) {
        if( a instanceof Source sa && b instanceof Source sb )
            return sa.node() == sb.node() && sa.uri().equals(sb.uri());
        if( a instanceof Method ma && b instanceof Method mb )
            return ma.method() == mb.method();
        if( a instanceof Property pa && b instanceof Property pb )
            return pa.property() == pb.property();
        if( a instanceof Type ta && b instanceof Type tb )
            return ta.type() == tb.type();
        if( a instanceof NamedParam na && b instanceof NamedParam nb )
            return na.param() == nb.param();
        if( a instanceof FeatureFlag fa && b instanceof FeatureFlag fb )
            return fa.property() == fb.property();
        return false;
    }

    /**
     * A declaration in a script of the workspace: a top-level
     * declaration, a param or local variable (its binder), an enum
     * constant, or the entry workflow of an included pipeline.
     *
     * @param uri the script that declares it
     * @param node the declaration or binder
     * @param name the declared name, or null if it has none (the entry
     *     workflow, an implicit {@code it})
     */
    record Source(URI uri, Node node, Name name) implements Definition {}

    /** A method of the standard library or of a plugin. */
    record Method(MethodDecl method) implements Definition {}

    /** A property of the standard library: a constant, namespace or field. */
    record Property(PropertyDecl property) implements Definition {}

    /** A type of the standard library, or a class of {@code lib/}. */
    record Type(TypeDecl type) implements Definition {}

    /** A named argument of a method. */
    record NamedParam(ParamDecl.NamedParam param) implements Definition {}

    /**
     * A feature flag, such as {@code nextflow.enable.types}.
     *
     * @param name the qualified name of the flag
     * @param property
     */
    record FeatureFlag(String name, PropertyDecl property) implements Definition {}

}
