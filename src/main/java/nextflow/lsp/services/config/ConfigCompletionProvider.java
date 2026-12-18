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
package nextflow.lsp.services.config;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

import nextflow.config.spec.SpecNode;
import nextflow.lang.ast.ConfigStmt;
import nextflow.lang.ast.Expr;
import nextflow.lang.ast.Name;
import nextflow.lang.ast.Node;
import nextflow.lang.resolve.Symbol;
import nextflow.lang.types.ConfigTypes;
import nextflow.lang.types.Stdlib;
import nextflow.lang.types.Type;
import nextflow.lsp.ast.CompletionHelper;
import nextflow.lsp.ast.ConfigView;
import nextflow.lsp.ast.Labels;
import nextflow.lsp.services.CompletionProvider;
import nextflow.lsp.util.LanguageServerUtils;
import nextflow.lsp.util.Logger;
import org.eclipse.lsp4j.CompletionItem;
import org.eclipse.lsp4j.CompletionItemKind;
import org.eclipse.lsp4j.CompletionList;
import org.eclipse.lsp4j.InsertTextFormat;
import org.eclipse.lsp4j.InsertTextMode;
import org.eclipse.lsp4j.MarkupContent;
import org.eclipse.lsp4j.MarkupKind;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.jsonrpc.messages.Either;

/**
 * Provide suggestions for an incomplete expression or statement
 * based on available definitions and the surrounding context in
 * the AST.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
public class ConfigCompletionProvider implements CompletionProvider {

    private static final Stdlib STDLIB = Stdlib.standard();

    private static Logger log = Logger.getInstance();

    private ConfigView ast;
    private URI uri;
    private CompletionHelper ch;

    public ConfigCompletionProvider(ConfigView ast, int maxItems) {
        this.ast = ast;
        this.ch = new CompletionHelper(maxItems);
    }

    @Override
    public Either<List<CompletionItem>, CompletionList> completion(TextDocumentIdentifier textDocument, Position position) {
        if( ast == null ) {
            log.error("ast cache is empty while providing completions");
            return Either.forLeft(Collections.emptyList());
        }

        this.uri = URI.create(textDocument.getUri());
        if( !ast.hasAST(uri) || ast.getResolution(uri) == null )
            return Either.forLeft(Collections.emptyList());

        var nodeStack = ast.getNodesAtPosition(uri, position);
        // a literal value is completed as its setting or include
        if( nodeStack.size() > 1 && isLiteral(nodeStack.get(0)) && nodeStack.get(1) instanceof ConfigStmt )
            nodeStack = nodeStack.subList(1, nodeStack.size());
        var spec = ast.getSpec(uri);
        if( nodeStack.size() <= 1 )
            return Either.forLeft(topLevelItems(spec));

        var offset = LanguageServerUtils.toOffset(ast.getSource(uri), position);
        if( isConfigExpression(nodeStack, offset) ) {
            addCompletionItems(nodeStack, offset);
        }
        else {
            var names = currentConfigScope(nodeStack, offset);
            if( names.isEmpty() )
                return Either.forLeft(topLevelItems(spec));
            addConfigOptions(names, spec);
        }

        return ch.isIncomplete()
            ? Either.forRight(new CompletionList(true, ch.getItems()))
            : Either.forLeft(ch.getItems());
    }

    private static boolean isLiteral(Node node) {
        return node instanceof Expr.StrLit || node instanceof Expr.IntLit || node instanceof Expr.FloatLit
            || node instanceof Expr.BoolLit || node instanceof Expr.NullLit;
    }

    /**
     * Check whether a position is in the value of a config setting,
     * rather than in its name.
     */
    private static boolean isConfigExpression(List<Node> nodeStack, int offset) {
        var inExpression = false;
        for( var node : nodeStack ) {
            if( node instanceof ConfigStmt.Assign assign )
                return inExpression && offset > pathEnd(assign);
            if( node instanceof ConfigStmt )
                return inExpression;
            if( node instanceof Expr )
                inExpression = true;
        }
        return false;
    }

    private static int pathEnd(ConfigStmt.Assign assign) {
        var path = assign.path();
        return path.get(path.size() - 1).span().end();
    }

    private void addCompletionItems(List<Node> nodeStack, int offset) {
        var offsetNode = nodeStack.get(0);

        // TODO(java21): pattern switch
        if( offsetNode instanceof Expr.Ident ident ) {
            // e.g. "foo "
            //          ^
            var namePrefix = prefix(ident.name(), ident.span().start(), offset);
            log.debug("completion variable -- '" + namePrefix + "'");
            addItemsFromScope(offsetNode, namePrefix);
        }
        else if( offsetNode instanceof Expr.Call call && isOnName(call.name(), call.receiver(), offset) ) {
            var namePrefix = prefix(call.name(), offset);
            log.debug("completion method call -- '" + namePrefix + "'");
            if( call.receiver() == null ) {
                // e.g. "foo ()"
                //          ^
                addItemsFromScope(offsetNode, namePrefix);
            }
            else {
                // e.g. "foo.bar ()"
                //              ^
                addItemsFromObjectScope(call.receiver(), true, namePrefix);
            }
        }
        else if( offsetNode instanceof Expr.Property pe && isOnName(pe.name(), pe.receiver(), offset) ) {
            // e.g. "foo.bar "
            //              ^
            var namePrefix = prefix(pe.name(), offset);
            log.debug("completion property -- '" + namePrefix + "'");
            addItemsFromObjectScope(pe.receiver(), false, namePrefix);
        }
        else if( offsetNode instanceof Expr.New ) {
            // e.g. "new Foo ()"
            //              ^
            log.debug("completion constructor call");
        }
        else if( offsetNode instanceof Expr.Closure closure ) {
            // e.g. a blank line after the last statement of a closure,
            // which is outside of its body, or the end of the closure
            log.debug("completion closure");
            var node = offset >= closure.span().end() ? nodeStack.get(1) : closure.body() != null ? closure.body() : closure;
            addItemsFromScope(node, "");
        }
        else {
            log.debug("completion " + offsetNode.getClass().getSimpleName());
            addItemsFromScope(offsetNode, "");
        }
    }

    /**
     * Check whether an offset is on the name of a call, property or
     * directive: anywhere after the dot of a member and up to the end of
     * its name, which can be missing or on the next line, or else on the
     * name itself.
     */
    private boolean isOnName(Name name, Expr receiver, int offset) {
        if( receiver != null ) {
            var dot = ast.getSource(uri).text().indexOf('.', receiver.span().end());
            return dot != -1 && offset > dot && (name.isMissing() || offset <= name.span().end());
        }
        return name.span().start() <= offset && offset <= name.span().end();
    }

    /**
     * Get the name that completion items must start with: the name at the
     * offset, or none if the name is after the offset (e.g. on the next
     * line after a dot).
     */
    private static String prefix(Name name, int offset) {
        return prefix(name.text(), name.span().start(), offset);
    }

    private static String prefix(String name, int start, int offset) {
        return offset < start ? "" : name;
    }

    private void addItemsFromScope(Node node, String namePrefix) {
        var resolution = ast.getResolution(uri);
        var scope = resolution.scopeAt(ast.getParents(uri), node);
        ch.addItemsFromScope(scope, null, namePrefix);
    }

    private void addItemsFromObjectScope(Expr receiver, boolean methodsOnly, String namePrefix) {
        var resolution = ast.getResolution(uri);
        var classDecl = CompletionHelper.classDecl(resolution.refs().get(receiver));
        if( classDecl != null ) {
            ch.addMembers(classDecl, true, methodsOnly, namePrefix);
            return;
        }
        // the params of the config file, which is a map in other respects
        var params = ast.getParams(uri);
        if( params != null && receiver instanceof Expr.Ident ident && "params".equals(ident.name()) && resolution.refs().get(ident) instanceof Symbol.Builtin ) {
            if( !methodsOnly )
                ch.addFields(params, namePrefix);
            return;
        }
        Type type;
        try {
            var types = new ConfigTypes(STDLIB, ast.getConfigModule(uri), resolution, (ident) -> params);
            type = types.typeOf(receiver);
        }
        catch( RuntimeException e ) {
            return;
        }
        ch.addMembers(STDLIB, type, methodsOnly, namePrefix);
    }

    /**
     * Get the names of the config scope at a position, without the
     * profile that it is in, and the names before the last of an
     * incomplete setting.
     */
    private List<String> currentConfigScope(List<Node> nodeStack, int offset) {
        var names = new ArrayList<String>();
        for( int i = nodeStack.size() - 1; i >= 0; i-- ) {
            if( nodeStack.get(i) instanceof ConfigStmt.Scope scope )
                names.add(scope.name().text());
        }
        if( names.size() >= 2 && "profiles".equals(names.get(0)) ) {
            names.remove(0);
            names.remove(0);
        }
        var offsetNode = innermostStatement(nodeStack);
        if( offsetNode instanceof ConfigStmt.Assign assign ) {
            var path = assign.path();
            for( int i = 0; i < path.size() - 1; i++ )
                names.add(path.get(i).text());
        }
        if( offsetNode instanceof ConfigStmt.Error error ) {
            var text = incompleteText(error, offset);
            for( var name : text.split("\\.") ) {
                if( !name.isEmpty() )
                    names.add(name);
            }
            if( !text.endsWith(".") && !names.isEmpty() )
                names.remove(names.size() - 1);
        }
        return names;
    }

    private static Node innermostStatement(List<Node> nodeStack) {
        for( var node : nodeStack ) {
            if( node instanceof ConfigStmt )
                return node;
        }
        return null;
    }

    /**
     * Get the name that is being typed in an incomplete statement: the
     * text up to the position, from the last whitespace.
     */
    private String incompleteText(ConfigStmt.Error error, int offset) {
        var source = ast.getSource(uri);
        var span = error.span();
        var end = Math.min(Math.max(offset, span.start()), span.end());
        var text = source.text().substring(span.start(), end);
        var start = text.length();
        while( start > 0 && !Character.isWhitespace(text.charAt(start - 1)) )
            start--;
        return text.substring(start);
    }

    private void addConfigOptions(List<String> names, SpecNode.Scope spec) {
        var scope = spec != null ? spec.getScope(names) : null;
        if( scope == null )
            return;
        scope.children().forEach((name, child) -> {
            if( child instanceof SpecNode.Option option )
                ch.addItem(configOption(name, option.description(), typeNames(option)));
            else
                ch.addItem(configScope(name, child.description()));
        });
    }

    private static List<CompletionItem> topLevelItems(SpecNode.Scope spec) {
        var result = new ArrayList<CompletionItem>();
        if( spec == null )
            return result;
        spec.children().forEach((name, child) -> {
            if( child instanceof SpecNode.Option option ) {
                result.add(configOption(name, option.description(), typeNames(option)));
            }
            else {
                result.add(configScope(name, child.description()));
                result.add(configScopeBlock(name, child.description()));
            }
        });
        return result;
    }

    private static CompletionItem configScope(String name, String description) {
        var item = new CompletionItem(name);
        item.setKind(CompletionItemKind.Property);
        item.setDocumentation(markdown(description));
        return item;
    }

    private static CompletionItem configScopeBlock(String name, String description) {
        var insertText = String.format(
            """
            %s {
                $1
            }
            """, name);

        var item = new CompletionItem(name + " {");
        item.setKind(CompletionItemKind.Property);
        item.setDocumentation(markdown(description));
        item.setInsertText(insertText.trim());
        item.setInsertTextFormat(InsertTextFormat.Snippet);
        item.setInsertTextMode(InsertTextMode.AdjustIndentation);
        return item;
    }

    private static String typeNames(SpecNode.Option option) {
        return option.types().stream()
            .map(type -> Stdlib.displayName(type))
            .distinct()
            .sorted()
            .collect(Collectors.joining(" | "));
    }

    private static CompletionItem configOption(String name, String description, String types) {
        var item = new CompletionItem(name);
        item.setKind(CompletionItemKind.Property);
        item.setDetail(String.format("%s: %s", name, types));
        item.setDocumentation(markdown(description));
        item.setInsertText(String.format("%s = $1", name));
        item.setInsertTextFormat(InsertTextFormat.Snippet);
        item.setInsertTextMode(InsertTextMode.AdjustIndentation);
        return item;
    }

    private static MarkupContent markdown(String description) {
        var value = Labels.description(description);
        return new MarkupContent(MarkupKind.MARKDOWN, value != null ? value : "");
    }

}
