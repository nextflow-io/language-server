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
import java.util.List;
import java.util.stream.Collectors;

import nextflow.lang.analysis.ScriptAnalysis;
import nextflow.lang.ast.Arg;
import nextflow.lang.ast.Decl;
import nextflow.lang.ast.Directive;
import nextflow.lang.ast.Expr;
import nextflow.lang.ast.Node;
import nextflow.lang.ast.Param;
import nextflow.lang.ast.Section;
import nextflow.lang.ast.TypeRef;
import nextflow.lang.format.Formatter;
import nextflow.lang.format.FormattingOptions;
import nextflow.lang.resolve.Module;
import nextflow.lang.resolve.Resolution;
import nextflow.lang.resolve.Symbol;
import nextflow.lang.source.Comment;
import nextflow.lang.types.MethodDecl;
import nextflow.lang.types.ParamDecl;
import nextflow.lang.types.PropertyDecl;
import nextflow.lang.types.Type;
import nextflow.lang.types.TypeDecl;
import nextflow.lang.types.Typing;
import nextflow.lsp.util.Logger;
import nextflow.script.dsl.ProcessDsl;

/**
 * The labels and documentation of definitions, for hover hints.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
public final class Labels {

    private static final FormattingOptions FORMATTING = new FormattingOptions(4, true, false, false, false);

    private Labels() {
    }

    /**
     * The results of the build of a script, which the labels of its
     * declarations are made from.
     *
     * @param module
     * @param resolution
     * @param typing the types of a typed script without errors, or null
     * @param analysis the analysis of the script, for on-demand types, or null
     */
    public record Context(Module module, Resolution resolution, Typing typing, ScriptAnalysis analysis) {

        /**
         * Get the context of a script of a view, or null if the script
         * is unknown.
         *
         * @param view
         * @param uri
         */
        public static Context of(ScriptView view, URI uri) {
            var module = view.getModule(uri);
            var resolution = view.getResolution(uri);
            if( module == null || resolution == null )
                return null;
            return new Context(module, resolution, view.getTyping(uri), view.getAnalysis(uri));
        }

        /**
         * Get the context of an analysed script.
         *
         * @param analysis
         * @param module
         */
        public static Context of(ScriptAnalysis analysis, Module module) {
            return new Context(module, analysis.resolution(module), analysis.typing(module), analysis);
        }

        private Type typeOf(Expr expr) {
            var result = typing != null ? typing.types().get(expr) : null;
            if( result == null && analysis != null ) {
                try {
                    result = analysis.typeOf(module, expr);
                }
                catch( RuntimeException e ) {
                    // the analysis does not have the module of this build
                }
            }
            return result;
        }

        private Type typeOf(Node binder) {
            var result = typing != null ? typing.types().get(binder) : null;
            if( result == null && analysis != null && resolution.decls().get(binder) instanceof Symbol.Local local ) {
                try {
                    result = analysis.typeOf(module, local);
                }
                catch( RuntimeException e ) {
                    // the analysis does not have the module of this build
                }
            }
            return result;
        }

    }

    /**
     * Get the label of a definition, or null.
     *
     * @param definition
     * @param context the context of the script of a source definition
     */
    public static String label(Definition definition, Context context) {
        // TODO(java21): pattern switch
        if( definition instanceof Definition.Source source )
            return context != null ? sourceLabel(source.node(), context) : localLabel(source);
        if( definition instanceof Definition.Method method )
            return methodLabel(method.signature());
        if( definition instanceof Definition.Property property )
            return propertyLabel(property.property());
        if( definition instanceof Definition.Type type )
            return typeLabel(type.type());
        if( definition instanceof Definition.Member member )
            return typed(member.name(), member.type());
        if( definition instanceof Definition.NamedParam namedParam )
            return typed(namedParam.param().name(), namedParam.param().type());
        if( definition instanceof Definition.FeatureFlag flag )
            return "(feature flag) " + flag.name();
        return null;
    }

    /**
     * Get the documentation of a definition, or null.
     *
     * @param definition
     * @param context the context of the script of a source definition
     */
    public static String documentation(Definition definition, Context context) {
        if( definition instanceof Definition.Source source )
            return context != null ? docComment(source.node(), context) : null;
        if( definition instanceof Definition.Method method ) {
            var result = description(method.method().description());
            var options = namedParams(method.method());
            if( options != null )
                result = (result != null ? result : "") + options;
            return result;
        }
        if( definition instanceof Definition.Property property )
            return description(property.property().description());
        if( definition instanceof Definition.Type type )
            return description(type.type().description());
        if( definition instanceof Definition.FeatureFlag flag )
            return description(flag.property().description());
        return null;
    }

    // -- script declarations

    private static String sourceLabel(Node node, Context context) {
        // TODO(java21): pattern switch
        if( node instanceof Decl.Function d )
            return functionLabel(d, context);
        if( node instanceof Decl.Process d )
            return processLabel(d, context);
        if( node instanceof Decl.Workflow d )
            return workflowLabel(d, context);
        if( node instanceof Decl.UnnamedWorkflow || node instanceof Decl.Snippet )
            return entryWorkflowLabel(context, null);
        if( node instanceof Decl.Params d )
            return paramsLabel(d, context);
        if( node instanceof Decl.Agent d )
            return "agent " + d.name().text();
        if( node instanceof Decl.RecordType d )
            return "record " + d.name().text();
        if( node instanceof Decl.EnumType d )
            return "enum " + d.name().text();
        if( node instanceof Decl.EnumConstant d )
            return enumConstantLabel(d, context);
        if( node instanceof Decl.WorkflowOutput d )
            return d.type() != null ? d.name().text() + ": " + Formatter.format(d.type()) : d.name().text();
        if( node instanceof Param p )
            return paramLabel(p, context);
        if( node instanceof Expr.Ident ident )
            return typed(ident.name(), context.typeOf((Node) ident));
        if( node instanceof Expr.Closure closure )
            return typed("it", context.typeOf((Node) closure));
        return null;
    }

    /**
     * Get the label of a local variable or param of a config file, which
     * has no types.
     */
    private static String localLabel(Definition.Source source) {
        if( source.node() instanceof Expr.Closure )
            return "it";
        if( source.node() instanceof Param || source.node() instanceof Expr.Ident )
            return source.name().text();
        return null;
    }

    private static String functionLabel(Decl.Function node, Context context) {
        var builder = new StringBuilder();
        builder.append("def ");
        builder.append(node.name().text());
        builder.append('(');
        builder.append(node.params().stream().map(p -> paramLabel(p, context)).collect(Collectors.joining(", ")));
        builder.append(')');
        var returnType = context.typing() != null ? context.typing().returnTypes().get(node) : null;
        if( hasType(returnType) ) {
            builder.append(" -> ");
            builder.append(returnType.display());
        }
        else if( node.returnType() != null && !node.legacyReturnType() ) {
            builder.append(" -> ");
            builder.append(Formatter.format(node.returnType()));
        }
        return builder.toString();
    }

    private static String paramLabel(Param node, Context context) {
        if( node.type() != null && !node.legacyType() )
            return node.name().text() + ": " + Formatter.format(node.type());
        return typed(node.name().text(), context.typeOf((Node) node));
    }

    private static String enumConstantLabel(Decl.EnumConstant node, Context context) {
        for( var decl : context.module().root().decls() ) {
            if( decl instanceof Decl.EnumType et && et.constants().contains(node) )
                return node.name().text() + ": " + et.name().text();
        }
        return node.name().text();
    }

    private static String workflowLabel(Decl.Workflow node, Context context) {
        var out = new Printer();
        out.append("workflow ").append(node.name().text()).append(" {\n");
        out.indent++;
        out.line("take:");
        var takes = node.take() != null ? node.take().params() : List.<Param>of();
        if( takes.isEmpty() )
            out.line("<none>");
        for( var take : takes ) {
            out.appendIndent();
            typedInput(take, context, out);
            out.append("\n");
        }
        out.append("\n");
        out.line("emit:");
        var emit = node.emit();
        if( emit == null || (emit instanceof Section.EmitNamed en && en.outputs().isEmpty()) )
            out.line("<none>");
        else if( emit instanceof Section.EmitValue ev )
            typedOutputLine(ev.value(), context, out);
        else if( emit instanceof Section.EmitNamed en )
            namedOutputLines(en.outputs(), context, out);
        out.indent--;
        out.append("}");
        return out.toString();
    }

    /**
     * Get the label of the entry workflow of a script, which is shown
     * with the params and output blocks of the script as its inputs and
     * outputs, since that is how it is called when another pipeline
     * includes it.
     *
     * @param context
     * @param name the alias of an included pipeline, or null
     */
    public static String entryWorkflowLabel(Context context, String name) {
        Decl.Params params = null;
        Decl.Output outputs = null;
        for( var decl : context.module().root().decls() ) {
            if( decl instanceof Decl.Params d )
                params = d;
            if( decl instanceof Decl.Output d )
                outputs = d;
        }
        var out = new Printer();
        out.append("workflow ").append(name != null ? name : "<entry>");
        if( params == null && outputs == null )
            return out.toString();
        out.append(" {\n");
        out.indent++;
        out.line("params:");
        if( params == null || params.params().isEmpty() )
            out.line("<none>");
        for( var param : params != null ? params.params() : List.<Param>of() ) {
            out.appendIndent();
            typedInput(param, context, out);
            out.append("\n");
        }
        out.append("\n");
        out.line("output:");
        if( outputs == null || outputs.outputs().isEmpty() )
            out.line("<none>");
        for( var output : outputs != null ? outputs.outputs() : List.<Decl.WorkflowOutput>of() ) {
            out.appendIndent();
            out.append(output.name().text());
            if( output.type() != null ) {
                out.append(": ");
                typeAnnotation(output.type(), context, out);
            }
            out.append("\n");
        }
        out.indent--;
        out.append("}");
        return out.toString();
    }

    private static String paramsLabel(Decl.Params node, Context context) {
        var out = new Printer();
        out.append("params {\n");
        out.indent++;
        for( var param : node.params() ) {
            out.appendIndent();
            typedInput(param, context, out);
            out.append("\n");
        }
        out.indent--;
        out.append("}");
        return out.toString();
    }

    private static String processLabel(Decl.Process node, Context context) {
        var out = new Printer();
        out.append("process ").append(node.name().text()).append(" {\n");
        out.indent++;
        out.line("input:");
        // TODO(java21): pattern switch
        if( node.input() instanceof Section.Input s && !s.inputs().isEmpty() ) {
            for( var input : s.inputs() ) {
                out.appendIndent();
                if( input instanceof Param p )
                    typedInput(p, context, out);
                else if( input instanceof Section.Destructure d )
                    destructuredInput(d, context, out);
                out.append("\n");
            }
        }
        else if( node.input() instanceof Section.LegacyInput s && !s.inputs().isEmpty() ) {
            for( var input : s.inputs() )
                out.line(legacyDirective(input, context));
        }
        else {
            out.line("<none>");
        }
        out.append("\n");
        out.line("output:");
        var output = node.output();
        if( output instanceof Section.OutputValue ov )
            typedOutputLine(ov.value(), context, out);
        else if( output instanceof Section.OutputNamed on && !on.outputs().isEmpty() )
            namedOutputLines(on.outputs(), context, out);
        else if( output instanceof Section.OutputLegacy ol && !ol.outputs().isEmpty() ) {
            for( var directive : ol.outputs() )
                out.line(legacyDirective(directive, context));
        }
        else
            out.line("<none>");
        out.indent--;
        out.append("}");
        return out.toString();
    }

    private static String legacyDirective(Directive node, Context context) {
        var args = node.args().stream()
            .map(arg -> formatArg(arg, context))
            .collect(Collectors.joining(", "));
        return args.isEmpty() ? node.name().text() : node.name().text() + " " + args;
    }

    private static String formatArg(Arg arg, Context context) {
        var source = context.module().source();
        if( arg instanceof Expr.NamedArg na )
            return na.name().text() + ": " + Formatter.format(na.value(), source, context.resolution(), FORMATTING);
        return Formatter.format((Expr) arg, source, context.resolution(), FORMATTING);
    }

    private static void typedInput(Param node, Context context, Printer out) {
        out.append(node.name().text());
        if( node.type() != null && !node.legacyType() ) {
            out.append(": ");
            typeAnnotation(node.type(), context, out);
        }
    }

    private static void typeAnnotation(TypeRef type, Context context, Printer out) {
        out.append(Formatter.format(type));
        var decl = context.resolution().typeDecls().get(type);
        if( decl != null && decl.kind() == TypeDecl.Kind.RECORD )
            recordBody(decl.properties(), out);
    }

    private static void destructuredInput(Section.Destructure node, Context context, Printer out) {
        if( node.kind() == Section.DestructureKind.RECORD ) {
            out.append("Record {\n");
            out.indent++;
            for( var field : node.fields() )
                out.line(paramLabel(field, context));
            out.indent--;
            out.appendIndent();
            out.append("}");
        }
        else {
            out.append("Tuple<");
            out.append(node.fields().stream().map(f -> paramLabel(f, context)).collect(Collectors.joining(", ")));
            out.append(">");
        }
    }

    private static void typedOutputLine(Expr value, Context context, Printer out) {
        out.appendIndent();
        outputType(context.typeOf(value), out);
        out.append("\n");
    }

    private static void namedOutputLines(List<Param> outputs, Context context, Printer out) {
        for( var output : outputs ) {
            out.appendIndent();
            out.append(output.name().text());
            if( output.type() != null && !output.legacyType() ) {
                out.append(": ");
                typeAnnotation(output.type(), context, out);
            }
            else {
                var type = context.typing() != null ? context.typing().types().get(output) : null;
                if( hasType(type) ) {
                    out.append(": ");
                    outputType(type, out);
                }
            }
            out.append("\n");
        }
    }

    private static void outputType(Type type, Printer out) {
        if( type instanceof Type.RecordType rt ) {
            out.append("Record");
            recordBody(rt, out);
        }
        else if( type instanceof Type.ClassType ct && ct.decl().kind() == TypeDecl.Kind.RECORD ) {
            out.append(ct.decl().name());
            recordBody(ct.decl().properties(), out);
        }
        else {
            out.append(type != null ? type.display() : Type.UNKNOWN.display());
        }
    }

    private static void recordBody(Type.RecordType type, Printer out) {
        if( type.fields().isEmpty() )
            return;
        out.append(" {\n");
        out.indent++;
        type.fields().forEach((name, fieldType) -> out.line(name + ": " + fieldType.display()));
        out.indent--;
        out.appendIndent();
        out.append("}");
    }

    private static void recordBody(List<PropertyDecl> fields, Printer out) {
        if( fields.isEmpty() )
            return;
        out.append(" {\n");
        out.indent++;
        for( var field : fields )
            out.line(field.name() + ": " + field.type().display());
        out.indent--;
        out.appendIndent();
        out.append("}");
    }

    // -- built-in definitions

    private static String typeLabel(TypeDecl type) {
        var kind =
            type.kind() == TypeDecl.Kind.RECORD ? "record " :
            type.kind() == TypeDecl.Kind.ENUM ? "enum " :
            "type ";
        return kind + type.name();
    }

    private static String propertyLabel(PropertyDecl property) {
        if( property.type() instanceof Type.ClassType ct && ct.decl().kind() == TypeDecl.Kind.NAMESPACE )
            return "(namespace) " + property.name();
        return typed(property.name(), property.type());
    }

    private static String methodLabel(MethodDecl method) {
        var owner = method.owner();
        var javaClass = owner.javaClass();
        if( javaClass == ProcessDsl.InputDslV1.class )
            return "(process input) " + method.name();
        if( javaClass == ProcessDsl.OutputDslV1.class )
            return "(process output) " + method.name();

        var builder = new StringBuilder();
        if( isOwnerVisible(owner) ) {
            builder.append(owner.name());
            builder.append(' ');
        }
        else if( Logger.isDebugEnabled() ) {
            builder.append('[');
            builder.append(owner.name());
            builder.append("] ");
        }
        builder.append(method.name());
        builder.append('(');
        builder.append(paramsLabel(method.params()));
        builder.append(')');
        if( hasType(method.returnType()) ) {
            builder.append(" -> ");
            builder.append(method.returnType().display());
        }
        return builder.toString();
    }

    private static boolean isOwnerVisible(TypeDecl owner) {
        // the functions of plugins share a placeholder owner of kind SCRIPT
        var kind = owner.kind();
        return kind != TypeDecl.Kind.DSL && kind != TypeDecl.Kind.NAMESPACE && kind != TypeDecl.Kind.SCRIPT;
    }

    /**
     * Get the label of the params of a method, with the options of a
     * map param as {@code [options]} at the end.
     *
     * @param params
     */
    public static String paramsLabel(List<ParamDecl> params) {
        var builder = new StringBuilder();
        var hasNamedParams = false;
        for( var param : params ) {
            if( !param.namedParams().isEmpty() ) {
                hasNamedParams = true;
                continue;
            }
            if( builder.length() > 0 )
                builder.append(", ");
            builder.append(param.name());
            if( param.vararg() )
                builder.append("...");
            if( hasType(param.type()) ) {
                builder.append(": ");
                builder.append(param.type().display());
            }
        }
        if( hasNamedParams ) {
            if( builder.length() > 0 )
                builder.append(", ");
            builder.append("[options]");
        }
        return builder.toString();
    }

    private static String namedParams(MethodDecl method) {
        var param = method.params().stream()
            .filter(p -> !p.namedParams().isEmpty())
            .findFirst()
            .orElse(null);
        if( param == null )
            return null;
        var builder = new StringBuilder();
        builder.append("\n\nAvailable options:\n");
        for( var namedParam : param.namedParams() ) {
            builder.append("\n`");
            builder.append(typed(namedParam.name(), namedParam.type()));
            builder.append("`\n");
        }
        return builder.toString();
    }

    private static String typed(String name, Type type) {
        return hasType(type) ? name + ": " + type.display() : name;
    }

    private static boolean hasType(Type type) {
        return type != null && type != Type.UNKNOWN && type != Type.OBJECT && type != Type.VOID;
    }

    // -- documentation

    /**
     * Get the text of a description, with the common indentation
     * removed, or null.
     *
     * @param description
     */
    public static String description(String description) {
        if( description == null )
            return null;
        var lines = description.split("\n", -1);
        var indent = Integer.MAX_VALUE;
        for( var line : lines ) {
            if( line.isBlank() )
                continue;
            var n = 0;
            while( n < line.length() && Character.isWhitespace(line.charAt(n)) )
                n++;
            indent = Math.min(indent, n);
        }
        var builder = new StringBuilder();
        for( var line : lines ) {
            if( builder.length() > 0 )
                builder.append('\n');
            builder.append(line.length() >= indent ? line.substring(indent) : line.strip());
        }
        var result = builder.toString().trim();
        return result.isEmpty() ? null : result;
    }

    private static String docComment(Node node, Context context) {
        var root = context.module().root();
        var source = context.module().source();
        var start = node.span().start();
        Comment result = null;
        for( var comment : root.comments() ) {
            if( comment.span().end() > start )
                break;
            result = comment;
        }
        if( result == null || result.kind() != Comment.Kind.BLOCK )
            return null;
        var text = source.text(result.span());
        if( !text.startsWith("/**") )
            return null;
        var between = source.text().substring(result.span().end(), start);
        if( !between.isBlank() )
            return null;
        return groovydocToMarkdown(text);
    }

    private static String groovydocToMarkdown(String content) {
        var lines = content.split("\n");
        var builder = new StringBuilder();
        var n = lines.length;
        // strip end of groovydoc comment
        if( n == 1 ) {
            var c = lines[0].indexOf("*/");
            if( c != -1 )
                lines[0] = lines[0].substring(0, c);
        }
        // strip start of groovydoc comment
        var first = lines[0];
        var lengthToRemove = Math.min(first.length(), 3);
        appendLine(builder, first.substring(lengthToRemove));
        // append lines that start with an asterisk (*), up to the first block tag
        for( int i = 1; i < n - 1; i++ ) {
            var line = lines[i];
            var star = line.indexOf('*');
            if( star == -1 )
                continue;
            var text = line.substring(star + 1);
            if( text.trim().startsWith("@") )
                break;
            appendLine(builder, text);
        }
        var result = builder.toString().trim();
        return result.isEmpty() ? null : result;
    }

    private static void appendLine(StringBuilder builder, String line) {
        line = reformatLine(line);
        if( line.length() == 0 )
            return;
        builder.append(line);
        builder.append('\n');
    }

    private static String reformatLine(String line) {
        line = line.replaceAll("<(\\w+)(?:\\s+\\w+(?::\\w+)?=(\"|\')[^\"\']*\\2)*\\s*(\\/{0,1})>", "<$1$3>");
        line = line.replaceAll("<pre>", "\n\n```\n");
        line = line.replaceAll("</pre>", "\n```\n");
        line = line.replaceAll("</?(em|i)>", "_");
        line = line.replaceAll("</?(strong|b)>", "**");
        line = line.replaceAll("</?code>", "`");
        line = line.replaceAll("<hr ?\\/>", "\n\n---\n\n");
        line = line.replaceAll("<(p|ul|ol|dl|li|dt|table|tr|div|blockquote)>", "\n\n");
        line = line.replaceAll("<br\\s*/?>\\s*", "  \n");
        line = line.replaceAll("<\\/{0,1}\\w+\\/{0,1}>", "");
        return line;
    }

    /**
     * Text with two-space indentation, as the labels are shown.
     */
    private static class Printer {

        private final StringBuilder builder = new StringBuilder();

        int indent;

        Printer append(String text) {
            builder.append(text);
            return this;
        }

        void appendIndent() {
            builder.append("  ".repeat(indent));
        }

        void line(String text) {
            appendIndent();
            builder.append(text);
            builder.append('\n');
        }

        @Override
        public String toString() {
            return builder.toString();
        }

    }

}
