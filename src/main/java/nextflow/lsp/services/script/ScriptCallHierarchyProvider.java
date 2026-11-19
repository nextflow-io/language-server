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
package nextflow.lsp.services.script;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

import nextflow.lang.ast.Decl;
import nextflow.lang.ast.Expr;
import nextflow.lang.ast.Node;
import nextflow.lang.source.Span;
import nextflow.lsp.ast.Definition;
import nextflow.lsp.ast.Definitions;
import nextflow.lsp.ast.Located;
import nextflow.lsp.ast.References;
import nextflow.lsp.ast.ScriptView;
import nextflow.lsp.services.CallHierarchyProvider;
import nextflow.lsp.util.LanguageServerUtils;
import org.eclipse.lsp4j.CallHierarchyIncomingCall;
import org.eclipse.lsp4j.CallHierarchyItem;
import org.eclipse.lsp4j.CallHierarchyOutgoingCall;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.SymbolKind;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.jsonrpc.CancelChecker;

/**
 * Provide the hierarchy of incoming/outgoing calls
 * for a given method or method call in a script.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
public class ScriptCallHierarchyProvider implements CallHierarchyProvider {

    private ScriptView ast;

    private CancelChecker cancelChecker;

    public ScriptCallHierarchyProvider(ScriptView ast) {
        this(ast, () -> {});
    }

    public ScriptCallHierarchyProvider(ScriptView ast, CancelChecker cancelChecker) {
        this.ast = ast;
        this.cancelChecker = cancelChecker;
    }

    /**
     * Prepare the call hierarchy item for a given method or method call.
     *
     * The client is expected to make subsequent requests for
     * incoming/outgoing calls when the call hierarchy item is expanded.
     *
     * @param textDocument
     * @param position
     */
    @Override
    public List<CallHierarchyItem> prepare(TextDocumentIdentifier textDocument, Position position) {
        var uri = URI.create(textDocument.getUri());
        var offsetNode = ast.getNodeAtPosition(uri, position);
        if( !OutgoingCalls.isCallable(offsetNode) && !(offsetNode instanceof Expr.Call) )
            return List.of();
        var item = item(uri, offsetNode, getName(offsetNode));
        return item != null ? List.of(item) : List.of();
    }

    private static String getName(Node node) {
        if( node instanceof Expr.Call call )
            return call.name().text();
        var name = Definitions.nameOf(node);
        return name != null ? name.text() : "<entry>";
    }

    private CallHierarchyItem item(URI uri, Node node, String name) {
        var range = range(uri, node);
        if( range == null )
            return null;
        return new CallHierarchyItem(name, SymbolKind.Method, uri.toString(), range, range);
    }

    private Range range(URI uri, Node node) {
        var source = ast.getSource(uri);
        return source != null ? LanguageServerUtils.toRange(source, node.span()) : null;
    }

    /**
     * Get the list of callers of a given method and the selection
     * range of each call.
     *
     * @param item
     */
    @Override
    public List<CallHierarchyIncomingCall> incomingCalls(CallHierarchyItem item) {
        var uri = URI.create(item.getUri());
        var offsetNode = ast.getNodeAtPosition(uri, item.getRange().getStart());
        var definition = Definitions.of(ast, uri, offsetNode);
        if( definition == null )
            return List.of();

        var callers = new LinkedHashMap<Located<Node>, List<Range>>();
        for( var ref : References.find(ast, definition, false, cancelChecker) ) {
            var refNode = ref.node();
            if( !(refNode instanceof Expr.Call || refNode instanceof Expr.Ident) )
                continue;
            var caller = getEnclosingCallable(ref.uri(), refNode);
            var range = range(ref.uri(), refNode);
            if( caller == null || range == null )
                continue;
            callers.computeIfAbsent(new Located<>(ref.uri(), caller), (k) -> new ArrayList<>()).add(range);
        }

        var result = new ArrayList<CallHierarchyIncomingCall>();
        callers.forEach((caller, ranges) -> {
            var from = item(caller.uri(), caller.node(), getName(caller.node()));
            if( from != null )
                result.add(new CallHierarchyIncomingCall(from, ranges));
        });
        return result;
    }

    private Node getEnclosingCallable(URI uri, Node node) {
        for( var current = node; current != null; current = ast.getParent(uri, current) ) {
            if( OutgoingCalls.isCallable(current) )
                return current;
        }
        return null;
    }

    /**
     * Get the list methods that are called by a given method and
     * the selection range of each call.
     *
     * @param item
     */
    @Override
    public List<CallHierarchyOutgoingCall> outgoingCalls(CallHierarchyItem item) {
        var uri = URI.create(item.getUri());
        var offsetNode = ast.getNodeAtPosition(uri, item.getRange().getStart());
        if( !(Definitions.of(ast, uri, offsetNode) instanceof Definition.Source source) || !OutgoingCalls.isCallable(source.node()) )
            return List.of();

        var calls = new LinkedHashMap<String, Expr.Call>();
        var ranges = new LinkedHashMap<String, List<Range>>();
        for( var call : OutgoingCalls.of((Decl) source.node()) ) {
            var name = call.name().text();
            var range = range(source.uri(), call.name().span());
            if( range == null )
                continue;
            calls.put(name, call);
            ranges.computeIfAbsent(name, (k) -> new ArrayList<>()).add(range);
        }

        var result = new ArrayList<CallHierarchyOutgoingCall>();
        calls.forEach((name, call) -> {
            var to = item(source.uri(), call, name);
            if( to != null )
                result.add(new CallHierarchyOutgoingCall(to, ranges.get(name)));
        });
        return result;
    }

    private Range range(URI uri, Span span) {
        var source = ast.getSource(uri);
        return source != null ? LanguageServerUtils.toRange(source, span) : null;
    }

}
