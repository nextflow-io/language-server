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
package nextflow.lsp.services.config;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import nextflow.config.spec.SpecNode;
import nextflow.lang.ast.ConfigStmt;
import nextflow.lang.ast.Expr;
import nextflow.lang.ast.Name;
import nextflow.lang.ast.Node;
import nextflow.lang.types.Stdlib;
import nextflow.lsp.ast.ConfigView;
import nextflow.lsp.ast.Definitions;
import nextflow.lsp.ast.Labels;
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
 * based on available definitions.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
public class ConfigHoverProvider implements HoverProvider {

    private ConfigView ast;

    public ConfigHoverProvider(ConfigView ast) {
        this.ast = ast;
    }

    @Override
    public Hover hover(TextDocumentIdentifier textDocument, Position position) {
        var uri = URI.create(textDocument.getUri());
        var nodeStack = ast.getNodesAtPosition(uri, position);
        if( nodeStack.isEmpty() )
            return null;

        var builder = new StringBuilder();

        var spec = ast.getSpec(uri);
        var content = getHoverContent(uri, nodeStack, spec != null ? spec : SpecNode.ROOT);
        if( content != null ) {
            builder.append(content);
            builder.append('\n');
        }

        if( Logger.isDebugEnabled() ) {
            var source = ast.getSource(uri);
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
                builder.append('\n');
            }
            builder.append("\n```");
        }

        var value = builder.toString();
        if( value.isEmpty() )
            return null;
        return new Hover(new MarkupContent(MarkupKind.MARKDOWN, value));
    }

    private String getHoverContent(URI uri, List<Node> nodeStack, SpecNode.Scope spec) {
        // a literal value shows the option that it is assigned to
        if( nodeStack.size() > 1 && isLiteral(nodeStack.get(0)) && nodeStack.get(1) instanceof ConfigStmt.Assign )
            nodeStack = nodeStack.subList(1, nodeStack.size());
        var offsetNode = nodeStack.get(0);
        if( offsetNode instanceof ConfigStmt.Assign assign ) {
            var names = getCurrentScope(nodeStack);
            for( var name : assign.path() )
                names.add(name.text());

            var fqName = String.join(".", names);
            var option = spec.getOption(names);
            if( option != null ) {
                var description = Labels.description(option.description());
                var builder = new StringBuilder();
                builder.append(String.format("`%s (%s)`", fqName, typeNames(option)));
                builder.append("\n\n");
                builder.append(description != null ? description : "");
                return builder.toString();
            }
            else if( Logger.isDebugEnabled() ) {
                return "`" + fqName + "`";
            }
        }

        if( offsetNode instanceof ConfigStmt.Scope || offsetNode instanceof ConfigStmt.Plugins || offsetNode instanceof ConfigStmt.Selector ) {
            var names = getCurrentScope(nodeStack);
            if( names.isEmpty() )
                return null;

            var scope = spec.getChild(names);
            if( scope != null ) {
                return Labels.description(scope.description());
            }
            else if( Logger.isDebugEnabled() ) {
                return "`" + String.join(".", names) + "`";
            }
        }

        var definition = Definitions.of(ast, uri, offsetNode);
        if( definition != null ) {
            var builder = new StringBuilder();

            var label = Labels.label(definition, null);
            if( label != null ) {
                builder.append("```nextflow\n");
                builder.append(label);
                builder.append("\n```");
            }

            var documentation = Labels.documentation(definition, null);
            if( documentation != null ) {
                builder.append("\n\n---\n\n");
                builder.append(documentation);
            }

            return builder.length() > 0 ? builder.toString() : null;
        }

        return null;
    }

    private static boolean isLiteral(Node node) {
        return node instanceof Expr.StrLit || node instanceof Expr.InterpStr
            || node instanceof Expr.IntLit || node instanceof Expr.FloatLit
            || node instanceof Expr.BoolLit || node instanceof Expr.NullLit;
    }

    /**
     * Get the names of the config scopes that enclose a node, outermost
     * first. Selectors are not scopes, and the scopes of a profile are
     * those of the config.
     *
     * @param nodeStack
     */
    private static List<String> getCurrentScope(List<Node> nodeStack) {
        var names = new ArrayList<String>();
        for( int i = nodeStack.size() - 1; i >= 0; i-- ) {
            var node = nodeStack.get(i);
            Name name = null;
            if( node instanceof ConfigStmt.Scope scope )
                name = scope.name();
            else if( node instanceof ConfigStmt.Plugins plugins )
                name = plugins.name();
            if( name != null )
                names.add(name.text());
        }
        if( names.size() >= 2 && "profiles".equals(names.get(0)) ) {
            names.remove(0);
            names.remove(0);
        }
        return names;
    }

    private static String typeNames(SpecNode.Option option) {
        return option.types().stream()
            .map(type -> Stdlib.displayName(type))
            .distinct()
            .sorted()
            .collect(Collectors.joining(" | "));
    }

}
