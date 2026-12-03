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
package nextflow.lsp.services;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Predicate;

import nextflow.lang.ast.Directive;
import nextflow.lang.ast.Expr;
import nextflow.lang.ast.Name;
import nextflow.lang.ast.Node;
import nextflow.lang.ast.Nodes;
import nextflow.lang.ast.Param;
import nextflow.lang.ast.Stmt;
import nextflow.lang.ast.TypeRef;
import nextflow.lang.resolve.Resolution;
import nextflow.lang.resolve.Symbol;
import nextflow.lang.source.SourceFile;
import nextflow.lang.source.Span;
import nextflow.lang.types.Type;
import nextflow.lang.types.TypeDecl;
import org.eclipse.lsp4j.SemanticTokens;
import org.eclipse.lsp4j.SemanticTokenTypes;

/**
 * Collect the semantic tokens of the expressions and statements of a
 * script or config file.
 *
 * A name is highlighted by what it refers to: a variable, a namespace,
 * a function (a call on a plain name that refers to exactly one
 * function, process or workflow, or any call with a target in a typed
 * script), a property, a parameter (a named argument or a param). The
 * literal parts of an interpolated string are highlighted as strings.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
public class SemanticTokensVisitor {

    public static final List<String> TOKEN_TYPES = List.of(
        SemanticTokenTypes.EnumMember,
        SemanticTokenTypes.Function,
        SemanticTokenTypes.Namespace,
        SemanticTokenTypes.Number,
        SemanticTokenTypes.Parameter,
        SemanticTokenTypes.Property,
        SemanticTokenTypes.String,
        SemanticTokenTypes.Type,
        SemanticTokenTypes.Variable
    );

    private final SourceFile source;

    private final Resolution resolution;

    private final Predicate<Node> hasTarget;

    private final boolean config;

    private final List<Token> tokens = new ArrayList<>();

    private boolean inInterp;

    private boolean inClosure;

    /**
     * @param source
     * @param resolution
     * @param hasTarget whether a call has a method target, in a typed
     *     script without errors or a config file, or null
     * @param config whether the file is a config file
     */
    public SemanticTokensVisitor(SourceFile source, Resolution resolution, Predicate<Node> hasTarget, boolean config) {
        this.source = source;
        this.resolution = resolution;
        this.hasTarget = hasTarget;
        this.config = config;
    }

    public void append(Name name, String type) {
        if( name != null )
            append(name.span(), type);
    }

    /**
     * Append a token for a span, one per line if it spans several lines.
     *
     * @param span
     * @param type
     */
    public void append(Span span, String type) {
        if( span == null || span.isNone() || span.length() <= 0 )
            return;
        var text = source.text();
        var start = span.start();
        for( int i = span.start(); i < span.end(); i++ ) {
            if( text.charAt(i) == '\n' ) {
                appendLine(start, i, type);
                start = i + 1;
            }
        }
        appendLine(start, span.end(), type);
    }

    private void appendLine(int start, int end, String type) {
        var text = source.text();
        // a line break is \r\n or \n
        if( end > start && text.charAt(end - 1) == '\r' )
            end--;
        if( end <= start )
            return;
        var line = source.line(start) - 1;
        var column = start - source.lineStart(line + 1);
        tokens.add(new Token(line, column, end - start, TOKEN_TYPES.indexOf(type)));
    }

    public SemanticTokens getTokens() {
        tokens.sort(Comparator.comparingInt(Token::line).thenComparingInt(Token::character));

        var data = new ArrayList<Integer>(tokens.size() * 5);
        int line = 0;
        int startChar = 0;
        for( var token : tokens ) {
            var deltaLine = token.line() - line;
            var deltaStartChar = deltaLine > 0
                ? token.character()
                : token.character() - startChar;
            data.add(deltaLine);
            data.add(deltaStartChar);
            data.add(token.length());
            data.add(token.type());
            data.add(0);
            line = token.line();
            startChar = token.character();
        }
        return new SemanticTokens(data);
    }

    /**
     * Append the tokens of a list of params: each name is a parameter.
     *
     * @param params
     */
    public void visitParams(List<Param> params) {
        for( var param : params ) {
            append(param.name(), SemanticTokenTypes.Parameter);
            visit(param.value());
        }
    }

    /**
     * Append the tokens of an expression, statement or any other node.
     *
     * @param node
     */
    public void visit(Node node) {
        // TODO(java21): pattern switch
        if( node == null || node instanceof TypeRef ) {
            return;
        }
        if( node instanceof Expr.Ident ident ) {
            visitIdent(ident);
        }
        else if( node instanceof Expr.Property pe ) {
            visit(pe.receiver());
            append(pe.name(), SemanticTokenTypes.Property);
        }
        else if( node instanceof Expr.Call call ) {
            visit(call.receiver());
            if( isFunction(call) )
                append(call.name(), SemanticTokenTypes.Function);
            call.args().forEach(this::visit);
            visit(call.trailing());
        }
        else if( node instanceof Directive directive ) {
            if( isFunction(directive) )
                append(directive.name(), SemanticTokenTypes.Function);
            directive.args().forEach(this::visit);
        }
        else if( node instanceof Expr.NamedArg namedArg ) {
            append(namedArg.name(), SemanticTokenTypes.Parameter);
            // the name of a process output (`emit: bam`) declares it
            if( isOutputName(namedArg) )
                append(namedArg.value().span(), SemanticTokenTypes.Variable);
            else
                visit(namedArg.value());
        }
        else if( node instanceof Expr.Closure closure ) {
            visitParams(closure.params());
            var saved = inClosure;
            inClosure = true;
            visit(closure.body());
            inClosure = saved;
        }
        else if( node instanceof Expr.InterpStr str ) {
            for( var part : str.parts() ) {
                if( part instanceof Expr.Text text ) {
                    append(text.span(), SemanticTokenTypes.String);
                }
                else if( part instanceof Expr.Interp interp ) {
                    var saved = inInterp;
                    inInterp = true;
                    visit(interp.expr());
                    inInterp = saved;
                }
            }
        }
        else if( node instanceof Expr.StrLit ) {
            // literals are highlighted only inside an interpolated string
            if( inInterp )
                append(node.span(), SemanticTokenTypes.String);
        }
        else if( node instanceof Expr.IntLit || node instanceof Expr.FloatLit ) {
            if( inInterp )
                append(node.span(), SemanticTokenTypes.Number);
        }
        else if( node instanceof Stmt.VarDecl decl ) {
            for( var param : decl.names() )
                append(param.name(), SemanticTokenTypes.Variable);
            visit(decl.init());
        }
        else if( node instanceof Param param ) {
            visit(param.value());
        }
        else {
            Nodes.forEachChild(node, this::visit);
        }
    }

    private void visitIdent(Expr.Ident node) {
        if( resolution == null )
            return;
        var symbol = resolution.refs().get(node);
        if( symbol == null )
            symbol = resolution.decls().get(node);
        var type = identType(symbol);
        if( type == null && symbol == null && isImplicitVariable(node) )
            type = SemanticTokenTypes.Variable;
        if( type != null )
            append(node.span(), type);
    }

    /**
     * Check whether a name without a symbol is a variable: {@code params}
     * outside the entry workflow, or a name in a closure of a config
     * file, such as a task input in a process setting.
     */
    private boolean isImplicitVariable(Expr.Ident node) {
        return "params".equals(node.name()) || (config && inClosure);
    }

    private boolean isOutputName(Expr.NamedArg node) {
        var name = node.name().text();
        if( !("emit".equals(name) || "topic".equals(name)) || !(node.value() instanceof Expr.Ident ident) )
            return false;
        return resolution == null || (resolution.refs().get(ident) == null && resolution.decls().get(ident) == null);
    }

    private static String identType(Symbol symbol) {
        // TODO(java21): pattern switch
        if( symbol instanceof Symbol.Local )
            return SemanticTokenTypes.Variable;
        if( symbol instanceof Symbol.Builtin b ) {
            if( b.property() != null )
                return isNamespace(b.property().type()) ? SemanticTokenTypes.Namespace : SemanticTokenTypes.Variable;
            if( !b.methods().isEmpty() )
                return SemanticTokenTypes.Function;
            return null;
        }
        if( symbol instanceof Symbol.TopLevel tl )
            return tl.isType() ? null : SemanticTokenTypes.Function;
        if( symbol instanceof Symbol.PipelinePart pp )
            return pp.isWorkflow() ? SemanticTokenTypes.Function : null;
        if( symbol instanceof Symbol.Unknown )
            return SemanticTokenTypes.Function;
        return null;
    }

    private static boolean isNamespace(Type type) {
        return type instanceof Type.ClassType ct && ct.decl().kind() == TypeDecl.Kind.NAMESPACE;
    }

    /**
     * Check whether a call or directive refers to exactly one function,
     * process or workflow, or has a method target in a typed script.
     */
    private boolean isFunction(Node node) {
        if( hasTarget != null && hasTarget.test(node) )
            return true;
        if( resolution == null )
            return false;
        if( node instanceof Expr.Call call && call.receiver() != null )
            return false;
        var symbol = resolution.refs().get(node);
        // TODO(java21): pattern switch
        // a function of a plugin is one function, even if it is overloaded
        if( symbol instanceof Symbol.Builtin b )
            return b.methods().size() == 1 || (!b.methods().isEmpty() && b.methods().get(0).owner().kind() == TypeDecl.Kind.SCRIPT);
        if( symbol instanceof Symbol.TopLevel tl ) {
            if( tl.isType() )
                return false;
            if( !tl.isFunction() )
                return true;
            var overloads = resolution.topLevel().getOrDefault(tl.name(), List.of());
            return overloads.stream().filter(s -> s instanceof Symbol.TopLevel other && other.isFunction()).count() <= 1;
        }
        if( symbol instanceof Symbol.PipelinePart pp )
            return pp.isWorkflow();
        return symbol instanceof Symbol.Unknown;
    }

    private static record Token(
        int line,
        int character,
        int length,
        int type
    ) {}

}
