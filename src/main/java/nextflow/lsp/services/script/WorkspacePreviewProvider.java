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
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import nextflow.lang.ast.Decl;
import nextflow.lang.ast.Expr;
import nextflow.lang.ast.Node;
import nextflow.lang.ast.Nodes;
import nextflow.lang.resolve.Resolution;
import nextflow.lang.resolve.Symbol;
import nextflow.lang.source.SourceFile;
import nextflow.lsp.ast.Definitions;
import nextflow.lsp.ast.ScriptView;
import org.eclipse.lsp4j.jsonrpc.CancelChecker;

/**
 * Preview the processes and workflows of every script in the
 * workspace, with the processes and workflows that each workflow
 * calls.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
public class WorkspacePreviewProvider {

    private ScriptView ast;

    private CancelChecker cancelChecker;

    public WorkspacePreviewProvider(ScriptView ast, CancelChecker cancelChecker) {
        this.ast = ast;
        this.cancelChecker = cancelChecker;
    }

    public Map<String,Object> preview() {
        var result = ast.getUris().stream()
            .filter(uri -> !ast.hasSyntaxErrors(uri))
            .flatMap(uri -> definitions(uri))
            .toList();
        return Map.of("result", result);
    }

    private Stream<? extends Object> definitions(URI uri) {
        cancelChecker.checkCanceled();
        var source = ast.getSource(uri);
        var resolution = ast.getResolution(uri);
        var processes = ast.getDeclarations(uri, Decl.Process.class).stream()
            .map(pn -> Map.of(
                "name", pn.name().text(),
                "type", "process",
                "path", uri.getPath(),
                "line", line(source, pn)
            ));
        var workflows = ast.getDeclarations(uri, Decl.class).stream()
            .filter(decl -> decl instanceof Decl.Workflow || decl instanceof Decl.UnnamedWorkflow)
            .map(wn -> Map.of(
                "name", wn instanceof Decl.Workflow w ? w.name().text() : "<entry>",
                "type", "workflow",
                "path", uri.getPath(),
                "line", line(source, wn),
                "children", children(wn, resolution)
            ));
        return Stream.concat(processes, workflows);
    }

    private static int line(SourceFile source, Decl decl) {
        return source.line(decl.span().start()) - 1;
    }

    private static List<? extends Object> children(Decl node, Resolution resolution) {
        if( resolution == null )
            return List.of();
        var main = node instanceof Decl.Workflow w ? w.main() : ((Decl.UnnamedWorkflow) node).main();
        if( main == null )
            return List.of();
        var calls = new ArrayList<Expr.Call>();
        collectCalls(main, calls);
        Set<Decl> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        var result = new ArrayList<Map<String,String>>();
        for( var call : calls ) {
            var symbol = resolution.refs().get(call);
            if( symbol instanceof Symbol.TopLevel tl && (tl.isProcess() || tl.isWorkflow()) ) {
                if( visited.add(tl.decl()) )
                    result.add(Map.of("name", Definitions.nameOf(tl.decl()).text(), "path", tl.module().uri().getPath()));
            }
            else if( symbol instanceof Symbol.PipelinePart pp && pp.isWorkflow() ) {
                if( visited.add(pp.decl()) )
                    result.add(Map.of("name", "<entry>", "path", pp.module().uri().getPath()));
            }
        }
        return result;
    }

    /**
     * Collect the calls on a plain name, each after the calls in its
     * receiver and arguments (as the former Groovy visitor did).
     *
     * @param node
     * @param result
     */
    private static void collectCalls(Node node, List<Expr.Call> result) {
        Nodes.forEachChild(node, (child) -> collectCalls(child, result));
        if( node instanceof Expr.Call call && call.receiver() == null && !call.name().isMissing() )
            result.add(call);
    }

}
