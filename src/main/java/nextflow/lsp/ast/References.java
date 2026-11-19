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
import java.util.ArrayList;
import java.util.List;

import nextflow.lang.ast.Decl;
import nextflow.lang.ast.Directive;
import nextflow.lang.ast.Expr;
import nextflow.lang.ast.Name;
import nextflow.lang.ast.Node;
import nextflow.lang.ast.Nodes;
import nextflow.lang.ast.TypeRef;
import nextflow.lang.resolve.Symbol;
import org.eclipse.lsp4j.jsonrpc.CancelChecker;

/**
 * Find the references of a definition in the scripts of a view.
 *
 * A script declaration is matched by the file, kind and name of the
 * declaration that a symbol refers to, so that a stale file, which
 * refers to a superseded declaration of a rebuilt file, still finds it.
 * Locals and built-in declarations are matched by identity.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
public final class References {

    private References() {
    }

    /**
     * Get the nodes that refer to a definition, with the declaration
     * first if requested, checking for cancellation every 1,024 nodes.
     *
     * @param view
     * @param target
     * @param includeDeclaration
     * @param cancelChecker
     */
    public static List<Located<Node>> find(ScriptView view, Definition target, boolean includeDeclaration, CancelChecker cancelChecker) {
        var result = new ArrayList<Located<Node>>();
        var source = target instanceof Definition.Source s ? s : null;
        if( source != null && includeDeclaration && isDeclaration(source) )
            result.add(new Located<>(source.uri(), source.node()));

        // a local is referenced only in its own file
        var key = source != null ? keyOf(view, source) : null;
        var uris = source != null && key == null ? List.of(source.uri()) : view.getUris();
        var count = new int[1];
        for( var uri : uris ) {
            var root = view.getRoot(uri);
            var resolution = view.getResolution(uri);
            if( root == null || resolution == null )
                continue;
            Nodes.walk(root, (node) -> {
                if( (++count[0] & 1023) == 0 )
                    cancelChecker.checkCanceled();
                if( source != null && node == source.node() )
                    return true;
                if( matches(view, uri, node, resolution.refs().get(node), target, key) )
                    result.add(new Located<>(uri, node));
                return true;
            });
        }
        return result;
    }

    private static boolean isDeclaration(Definition.Source source) {
        return source.name() != null || source.node() instanceof Decl;
    }

    private static boolean matches(ScriptView view, URI uri, Node node, Symbol symbol, Definition target, String key) {
        if( target instanceof Definition.Source source ) {
            if( symbol instanceof Symbol.Local local )
                return key == null && local.binder() == source.node();
            if( symbol != null )
                return key != null && key.equals(keyOf(symbol));
            if( node instanceof TypeRef.Named tr && isType(source) && tr.name().text().equals(source.name().text()) )
                return Definition.same(target, Definitions.of(view, uri, node));
            return false;
        }

        // built-in definitions
        if( symbol instanceof Symbol.Builtin builtin ) {
            if( target instanceof Definition.Property p )
                return builtin.property() == p.property();
            if( target instanceof Definition.Type t )
                return builtin.type() == t.type();
            if( target instanceof Definition.Method m && builtin.methods().contains(m.method()) )
                return builtin.methods().size() == 1 || Definition.same(target, Definitions.of(view, uri, node));
            return false;
        }
        if( symbol != null )
            return false;
        var name = memberName(node);
        if( name == null || !name.equals(builtinName(target)) )
            return false;
        return Definition.same(target, Definitions.of(view, uri, node));
    }

    private static boolean isType(Definition.Source source) {
        return source.node() instanceof Decl.RecordType || source.node() instanceof Decl.EnumType;
    }

    private static String memberName(Node node) {
        if( node instanceof Expr.Call call && call.receiver() != null )
            return call.name().text();
        if( node instanceof Expr.Property property )
            return property.name().text();
        if( node instanceof Expr.NamedArg namedArg )
            return namedArg.name().text();
        return null;
    }

    private static String builtinName(Definition target) {
        if( target instanceof Definition.Method m )
            return m.method().name();
        if( target instanceof Definition.Property p )
            return p.property().name();
        if( target instanceof Definition.NamedParam np )
            return np.param().name();
        return null;
    }

    /**
     * Get the key of a script declaration, or null for a local.
     */
    private static String keyOf(ScriptView view, Definition.Source source) {
        var node = source.node();
        if( node instanceof Decl.EnumConstant constant ) {
            var root = view.getScriptFile(source.uri());
            for( var decl : root != null ? root.decls() : List.<Decl>of() ) {
                if( decl instanceof Decl.EnumType et && et.constants().contains(constant) )
                    return enumConstantKey(source.uri(), et.name().text(), constant.name().text());
            }
            return null;
        }
        if( node instanceof Decl decl && isTopLevel(view, source.uri(), decl) )
            return declKey(source.uri(), decl);
        return null;
    }

    private static boolean isTopLevel(ScriptView view, URI uri, Decl decl) {
        var root = view.getScriptFile(uri);
        return root != null && root.decls().contains(decl);
    }

    private static String keyOf(Symbol symbol) {
        if( symbol instanceof Symbol.TopLevel tl )
            return declKey(tl.module().uri(), tl.decl());
        if( symbol instanceof Symbol.PipelinePart pp )
            return declKey(pp.module().uri(), pp.decl());
        if( symbol instanceof Symbol.EnumConstant ec )
            return enumConstantKey(ec.owner().module().uri(), ec.owner().name(), ec.name());
        return null;
    }

    private static String declKey(URI uri, Decl decl) {
        var name = Definitions.nameOf(decl);
        return uri + "|" + decl.getClass().getSimpleName() + "|" + (name != null ? name.text() : "");
    }

    private static String enumConstantKey(URI uri, String owner, String name) {
        return uri + "|EnumConstant|" + owner + "." + name;
    }

    /**
     * Get the name by which a node refers to a definition or declares
     * it, or null. For an include name, the alias is chosen if the
     * offset is in it.
     *
     * @param node
     * @param offset an offset in the node, or -1 for the alias, if any
     */
    public static Name referenceName(Node node, int offset) {
        if( node instanceof Decl.IncludeName in ) {
            var alias = in.alias();
            if( alias != null && (offset < 0 || offset >= alias.span().start()) )
                return alias;
            return in.name();
        }
        if( node instanceof Expr.Call call )
            return call.name();
        if( node instanceof Expr.NamedArg namedArg )
            return namedArg.name();
        if( node instanceof Expr.Property property )
            return property.name();
        if( node instanceof TypeRef.Named tr )
            return tr.name();
        if( node instanceof Directive directive )
            return directive.name();
        return Definitions.nameOf(node);
    }

}
