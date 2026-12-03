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
package nextflow.lsp.services.script;

import java.net.URI;
import java.util.List;

import nextflow.lang.ast.Decl;
import nextflow.lang.ast.Expr;
import nextflow.lang.ast.Node;
import nextflow.lang.ast.Param;
import nextflow.lsp.ast.AstView;
import nextflow.lsp.ast.Definition;
import nextflow.lsp.ast.Definitions;
import nextflow.lsp.ast.Labels;
import nextflow.lsp.ast.References;
import nextflow.lsp.ast.ScriptView;
import nextflow.lsp.services.HoverProvider;
import nextflow.lsp.util.LanguageServerUtils;
import nextflow.lsp.util.Logger;
import org.eclipse.lsp4j.Hover;
import org.eclipse.lsp4j.MarkupContent;
import org.eclipse.lsp4j.MarkupKind;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.TextDocumentIdentifier;

/**
 * Provide hints for an expression or statement when hovered
 * based on available definitions and doc comments.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
public class ScriptHoverProvider implements HoverProvider {

    private ScriptView ast;

    public ScriptHoverProvider(ScriptView ast) {
        this.ast = ast;
    }

    @Override
    public Hover hover(TextDocumentIdentifier textDocument, Position position) {
        var uri = URI.create(textDocument.getUri());
        var nodeStack = ast.getNodesAtPosition(uri, position);
        if( nodeStack.isEmpty() )
            return null;

        var offsetNode = nodeStack.get(0);
        // the value of a named argument, feature flag or param shows its definition
        var parent = nodeStack.size() > 1 ? nodeStack.get(1) : null;
        if( isLiteral(offsetNode) && (parent instanceof Expr.NamedArg || parent instanceof Decl.FeatureFlag || parent instanceof Param) )
            offsetNode = parent;
        var definition = Definitions.of(ast, uri, offsetNode);

        // don't show the hover hint of a declaration in its own body
        if( definition instanceof Definition.Source source && source.node() == offsetNode ) {
            var file = ast.getSource(uri);
            if( position.getLine() != file.line(offsetNode.span().start()) - 1 )
                definition = null;
        }

        var builder = new StringBuilder();

        var context = definition instanceof Definition.Source source ? Labels.Context.of(ast, source.uri()) : null;
        var label = isEntryWorkflow(definition) && context != null
            ? Labels.entryWorkflowLabel(context, getAlias(offsetNode, definition))
            : Labels.label(definition, context);
        if( label != null ) {
            builder.append("```nextflow\n");
            builder.append(label);
            builder.append("\n```");
        }

        var documentation = Labels.documentation(definition, context);
        if( documentation != null ) {
            builder.append("\n\n---\n\n");
            builder.append(documentation);
        }

        if( Logger.isDebugEnabled() )
            appendNodeStack(builder, ast, uri, nodeStack);

        var value = builder.toString();
        if( value.isEmpty() )
            return null;
        return new Hover(new MarkupContent(MarkupKind.MARKDOWN, value));
    }

    static boolean isLiteral(Node node) {
        return node instanceof Expr.StrLit || node instanceof Expr.InterpStr
            || node instanceof Expr.IntLit || node instanceof Expr.FloatLit
            || node instanceof Expr.BoolLit || node instanceof Expr.NullLit;
    }

    private static boolean isEntryWorkflow(Definition definition) {
        return definition instanceof Definition.Source source
            && (source.node() instanceof Decl.UnnamedWorkflow || source.node() instanceof Decl.Snippet);
    }

    /**
     * Get the name by which an included pipeline is referenced, or null
     * for the entry workflow itself.
     */
    private static String getAlias(Node node, Definition definition) {
        if( definition instanceof Definition.Source source && source.node() == node )
            return null;
        var name = References.referenceName(node, -1);
        return name != null ? name.text() : null;
    }

    /**
     * Append the node stack at the hover position, outermost first, for
     * debugging.
     */
    static void appendNodeStack(StringBuilder builder, AstView ast, URI uri, List<Node> nodeStack) {
        var source = ast.getSource(uri);
        var scripts = ast instanceof ScriptView sv ? sv : null;
        builder.append("\n\n---\n\n");
        builder.append("```\n");
        for( int i = 0; i < nodeStack.size(); i++ ) {
            var node = nodeStack.get(nodeStack.size() - 1 - i);
            var range = LanguageServerUtils.toRange(source, node.span());
            builder.append("  ".repeat(i));
            builder.append(node.getClass().getSimpleName());
            if( range != null ) {
                builder.append(String.format("(%d:%d-%d:%d)",
                    range.getStart().getLine() + 1, range.getStart().getCharacter() + 1,
                    range.getEnd().getLine() + 1, range.getEnd().getCharacter()));
            }
            if( node instanceof Expr expr && scripts != null ) {
                var type = typeOf(scripts, uri, expr);
                if( type != null ) {
                    builder.append(": ");
                    builder.append(type);
                }
            }
            builder.append('\n');
        }
        builder.append("\n```");
    }

    private static String typeOf(ScriptView ast, URI uri, Expr expr) {
        var module = ast.getModule(uri);
        var analysis = ast.getAnalysis(uri);
        if( module == null || analysis == null )
            return null;
        try {
            return analysis.typeOf(module, expr).display();
        }
        catch( RuntimeException e ) {
            return null;
        }
    }

}
