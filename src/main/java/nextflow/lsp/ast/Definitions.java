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
import nextflow.lang.ast.Param;
import nextflow.lang.ast.Section;
import nextflow.lang.ast.Stmt;
import nextflow.lang.ast.TypeRef;
import nextflow.lang.resolve.Module;
import nextflow.lang.resolve.Resolution;
import nextflow.lang.resolve.Symbol;
import nextflow.lang.types.ConfigTypes;
import nextflow.lang.types.MethodDecl;
import nextflow.lang.types.PropertyDecl;
import nextflow.lang.types.Stdlib;
import nextflow.lang.types.Type;
import nextflow.lang.types.TypeDecl;

/**
 * Find the definition that a node refers to.
 *
 * A script declaration is given as the node of the last build of its
 * file: a reference from a stale file, whose symbol holds a superseded
 * declaration, is mapped to the declaration with the same kind and name
 * in the current build.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
public final class Definitions {

    private static final Stdlib STDLIB = Stdlib.standard();

    private Definitions() {
    }

    /**
     * Get the definition that a node of a file refers to or declares,
     * or null.
     *
     * @param view
     * @param uri
     * @param node
     */
    public static Definition of(AstView view, URI uri, Node node) {
        if( node == null )
            return null;

        if( node instanceof Decl.FeatureFlag ff ) {
            var property = STDLIB.featureFlags().get(ff.name().text());
            return property != null ? new Definition.FeatureFlag(ff.name().text(), property) : null;
        }

        if( node instanceof Expr.Cast c )
            return of(view, uri, c.type());
        if( node instanceof Expr.New n )
            return of(view, uri, n.type());
        if( node instanceof Expr.InstanceOf io )
            return of(view, uri, io.type());

        var resolution = view.getResolution(uri);
        if( resolution == null )
            return null;

        if( node instanceof TypeRef.Named tr )
            return ofType(view, resolution, resolution.typeDecls().get(tr));

        // an implicit declaration is declared by its target, not by the assignment
        var declared = node instanceof Stmt.Assign ? null : resolution.decls().get(node);
        if( declared != null )
            return ofSymbol(view, uri, declared, node);

        var symbol = resolution.refs().get(node);
        if( symbol != null )
            return ofSymbol(view, uri, symbol, node);

        var member = ofMemberDeclaration(view, uri, node);
        if( member != null )
            return member;

        // the entry workflow declares no name
        if( node instanceof Decl.UnnamedWorkflow || node instanceof Decl.Snippet )
            return new Definition.Source(uri, node, null);

        return ofMember(view, uri, node);
    }

    private static Definition ofSymbol(AstView view, URI uri, Symbol symbol, Node node) {
        // TODO(java21): pattern switch
        if( symbol instanceof Symbol.Local local )
            return new Definition.Source(uri, local.binder(), nameOf(local.binder()));
        if( symbol instanceof Symbol.TopLevel tl )
            return source(view, tl.module(), tl.decl());
        if( symbol instanceof Symbol.PipelinePart pp )
            return source(view, pp.module(), pp.decl());
        if( symbol instanceof Symbol.EnumConstant ec )
            return enumConstant(view, ec);
        if( symbol instanceof Symbol.Builtin builtin ) {
            if( builtin.property() != null )
                return new Definition.Property(builtin.property());
            if( builtin.type() != null )
                return new Definition.Type(builtin.type());
            if( builtin.methods().isEmpty() )
                return null;
            var target = methodTarget(view, uri, node);
            if( target != null )
                return method(view, uri, original(target, builtin.methods()), target);
            return new Definition.Method(builtin.methods().get(0));
        }
        return null;
    }

    private static Definition ofType(AstView view, Resolution resolution, TypeDecl type) {
        if( type == null )
            return null;
        // a record or enum type of a script is found by its symbol
        for( var symbols : resolution.topLevel().values() ) {
            for( var symbol : symbols ) {
                if( symbol instanceof Symbol.TopLevel tl && tl.type() == type )
                    return source(view, tl.module(), tl.decl());
                if( symbol instanceof Symbol.PipelinePart pp && pp.type() == type )
                    return source(view, pp.module(), pp.decl());
            }
        }
        if( type.kind() == TypeDecl.Kind.RECORD || type.kind() == TypeDecl.Kind.ENUM )
            return null;
        return new Definition.Type(type);
    }

    private static Definition ofMember(AstView view, URI uri, Node node) {
        if( view instanceof ConfigView cv )
            return ofConfigMember(cv, uri, node);
        if( !(view instanceof ScriptView sv) )
            return null;
        var module = sv.getModule(uri);
        var analysis = sv.getAnalysis(uri);
        if( module == null || analysis == null )
            return null;
        try {
            if( node instanceof Expr.Call call ) {
                var target = analysis.methodTarget(module, call);
                return target != null ? method(view, uri, original(target, List.of()), target) : null;
            }
            if( node instanceof Expr.Property property )
                return ofProperty(sv, uri, property);
            if( node instanceof Expr.NamedArg namedArg ) {
                var target = analysis.namedParam(module, namedArg);
                return target != null ? new Definition.NamedParam(target) : null;
            }
        }
        catch( RuntimeException e ) {
            // the analysis does not have the module of this build
        }
        return null;
    }

    /**
     * Get the definition of a method call, with the signature of the call
     * target in a typed script, whose types are bound by the call.
     */
    private static Definition.Method method(AstView view, URI uri, MethodDecl method, MethodDecl target) {
        var typed = view instanceof ScriptView sv && sv.getTyping(uri) != null;
        return new Definition.Method(method, typed ? target : method);
    }

    /**
     * Get the definition of a property of a script: a member of the
     * receiver type, a param of the params block or of the parameter
     * schema, a record field, or else a property without declaration
     * if its type is known (e.g. a key of {@code task.ext}).
     */
    private static Definition ofProperty(ScriptView view, URI uri, Expr.Property node) {
        var module = view.getModule(uri);
        var analysis = view.getAnalysis(uri);
        var target = analysis.propertyTarget(module, node);
        if( target == null )
            target = schemaParam(view, uri, node);
        if( target != null )
            return new Definition.Property(target);
        var param = paramsBlockParam(view, uri, node);
        if( param != null )
            return param;
        var receiverType = analysis.typeOf(module, node.receiver());
        if( receiverType instanceof Type.ClassType ct ) {
            var field = sourceField(view, ct.decl(), node.name().text());
            if( field != null )
                return field;
        }
        var type = analysis.typeOf(module, node);
        if( type == null || type == Type.UNKNOWN || type == Type.OBJECT )
            return null;
        return new Definition.Member(node.name().text(), type);
    }

    /**
     * Get the param of the params block of a script that a property of
     * {@code params} refers to, or null.
     */
    private static Definition paramsBlockParam(ScriptView view, URI uri, Expr.Property node) {
        if( !(node.receiver() instanceof Expr.Ident ident) || !"params".equals(ident.name()) )
            return null;
        if( !(view.getResolution(uri).refs().get(ident) instanceof Symbol.Builtin) )
            return null;
        var root = view.getScriptFile(uri);
        for( var decl : root != null ? root.decls() : List.<Decl>of() ) {
            if( decl instanceof Decl.Params params )
                return field(uri, params.params(), node.name().text());
        }
        return null;
    }

    /**
     * Get the field of a record type, or the param of a params block,
     * that a type of a script declares, or null.
     */
    private static Definition sourceField(ScriptView view, TypeDecl type, String name) {
        var decl = type.node();
        List<Param> fields;
        if( decl instanceof Decl.RecordType rt )
            fields = rt.fields();
        else if( decl instanceof Decl.Params p )
            fields = p.params();
        else
            return null;
        for( var uri : view.getUris() ) {
            var root = view.getScriptFile(uri);
            if( root != null && root.decls().stream().anyMatch(d -> d == decl) )
                return field(uri, fields, name);
        }
        return null;
    }

    private static Definition field(URI uri, List<Param> fields, String name) {
        for( var field : fields ) {
            if( field.name().text().equals(name) )
                return new Definition.Source(uri, field, field.name());
        }
        return null;
    }

    /**
     * Get the definition of a member of a script declaration that has no
     * symbol: a record field, a param of a params block, or a workflow
     * output, and the publish target that names a workflow output.
     */
    private static Definition ofMemberDeclaration(AstView view, URI uri, Node node) {
        if( node instanceof Decl.WorkflowOutput wo )
            return new Definition.Source(uri, wo, wo.name());
        if( !(node instanceof Param param) )
            return null;
        var parent = view.getParent(uri, node);
        if( parent instanceof Decl.RecordType || parent instanceof Decl.Params )
            return new Definition.Source(uri, param, param.name());
        if( parent instanceof Section.Publish && view instanceof ScriptView sv ) {
            var root = sv.getScriptFile(uri);
            for( var decl : root != null ? root.decls() : List.<Decl>of() ) {
                if( !(decl instanceof Decl.Output output) )
                    continue;
                for( var wo : output.outputs() ) {
                    if( wo.name().text().equals(param.name().text()) )
                        return new Definition.Source(uri, wo, wo.name());
                }
            }
        }
        return null;
    }

    /**
     * Get the member that a property or method call of a config file
     * refers to, from the type of its receiver.
     */
    private static Definition ofConfigMember(ConfigView view, URI uri, Node node) {
        Expr receiver;
        if( node instanceof Expr.Property property )
            receiver = property.receiver();
        else if( node instanceof Expr.Call call && call.receiver() != null )
            receiver = call.receiver();
        else
            return null;
        var module = view.getConfigModule(uri);
        var resolution = view.getResolution(uri);
        if( module == null || resolution == null )
            return null;
        TypeDecl decl;
        ConfigTypes types;
        try {
            types = new ConfigTypes(STDLIB, module, resolution, (ident) -> null);
            decl = STDLIB.declOf(types.typeOf(receiver));
        }
        catch( RuntimeException e ) {
            return null;
        }
        if( decl == null )
            return null;
        if( node instanceof Expr.Property property ) {
            var target = decl.findProperty(property.name().text());
            if( target != null )
                return new Definition.Property(target);
            try {
                return new Definition.Member(property.name().text(), types.typeOf(property));
            }
            catch( RuntimeException e ) {
                return null;
            }
        }
        var call = (Expr.Call) node;
        var methods = decl.findMethods(call.name().text());
        var target = methods.stream()
            .filter(m -> m.params().size() == call.args().size())
            .findFirst()
            .orElse(methods.isEmpty() ? null : methods.get(0));
        return target != null ? new Definition.Method(target) : null;
    }

    /**
     * Get the param of the parameter schema that a property of
     * {@code params} refers to, or null.
     */
    private static PropertyDecl schemaParam(ScriptView view, URI uri, Expr.Property node) {
        if( !(node.receiver() instanceof Expr.Ident ident) || !"params".equals(ident.name()) )
            return null;
        var resolution = view.getResolution(uri);
        if( !(resolution.refs().get(ident) instanceof Symbol.Builtin) )
            return null;
        var schema = view.getParameterSchema(uri);
        if( schema == null || !(schema.paramsType() instanceof Type.ClassType ct) )
            return null;
        return ct.decl().findProperty(node.name().text());
    }

    private static MethodDecl methodTarget(AstView view, URI uri, Node node) {
        if( !(node instanceof Expr.Call || node instanceof Directive) || !(view instanceof ScriptView sv) )
            return null;
        var module = sv.getModule(uri);
        var analysis = sv.getAnalysis(uri);
        if( module == null || analysis == null )
            return null;
        try {
            return analysis.methodTarget(module, node);
        }
        catch( RuntimeException e ) {
            return null;
        }
    }

    /**
     * Get the declared method of a call target, which the analysis gives
     * with the type parameters bound by the call, and with the receiver
     * type as owner.
     *
     * @param target
     * @param candidates
     */
    static MethodDecl original(MethodDecl target, List<MethodDecl> candidates) {
        var all = new ArrayList<MethodDecl>(candidates);
        var owner = target.owner();
        all.addAll(owner.allMethods());
        if( owner.ops() != null )
            all.addAll(owner.ops().allMethods());
        for( var method : all ) {
            if( method == target )
                return method;
        }
        MethodDecl fallback = null;
        for( var method : all ) {
            if( !method.name().equals(target.name()) || method.params().size() != target.params().size() || method.isVarargs() != target.isVarargs() )
                continue;
            if( method.description() == target.description() )
                return method;
            if( fallback == null )
                fallback = method;
        }
        return fallback != null ? fallback : target;
    }

    /**
     * Get the declaration of a script as built last, or null if it is
     * no longer declared.
     *
     * @param view
     * @param module the module that the symbol was resolved in
     * @param decl
     */
    static Definition.Source source(AstView view, Module module, Decl decl) {
        var uri = module.uri();
        var current = view instanceof ScriptView sv ? sv.getModule(uri) : null;
        if( current == null || current == module )
            return new Definition.Source(uri, decl, nameOf(decl));
        var name = nameOf(decl);
        for( var other : current.root().decls() ) {
            if( other.getClass() != decl.getClass() )
                continue;
            var otherName = nameOf(other);
            if( name == null ? otherName == null : otherName != null && name.text().equals(otherName.text()) )
                return new Definition.Source(uri, other, otherName);
        }
        return null;
    }

    private static Definition enumConstant(AstView view, Symbol.EnumConstant ec) {
        var owner = source(view, ec.owner().module(), ec.owner().decl());
        if( owner == null || !(owner.node() instanceof Decl.EnumType et) )
            return null;
        for( var constant : et.constants() ) {
            if( constant.name().text().equals(ec.name()) )
                return new Definition.Source(owner.uri(), constant, constant.name());
        }
        return null;
    }

    /**
     * Get the name that a declaration or binder declares, or null.
     *
     * @param node
     */
    public static Name nameOf(Node node) {
        // TODO(java21): pattern switch
        if( node instanceof Decl.Function d )
            return d.name();
        if( node instanceof Decl.Process d )
            return d.name();
        if( node instanceof Decl.Workflow d )
            return d.name();
        if( node instanceof Decl.Agent d )
            return d.name();
        if( node instanceof Decl.RecordType d )
            return d.name();
        if( node instanceof Decl.EnumType d )
            return d.name();
        if( node instanceof Decl.EnumConstant d )
            return d.name();
        if( node instanceof Decl.WorkflowOutput d )
            return d.name();
        if( node instanceof Param p )
            return p.name();
        if( node instanceof Expr.Ident ident )
            return new Name(ident.span(), ident.name());
        return null;
    }

}
