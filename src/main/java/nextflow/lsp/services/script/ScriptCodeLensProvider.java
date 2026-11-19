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
import java.util.List;
import java.util.Map;
import java.util.Objects;

import nextflow.lang.ast.Decl;
import nextflow.lang.source.SourceFile;
import nextflow.lsp.ast.ScriptView;
import nextflow.lsp.services.CodeLensProvider;
import nextflow.lsp.services.script.dag.DataflowVisitor;
import nextflow.lsp.services.script.dag.MermaidRenderer;
import nextflow.lsp.util.Logger;
import nextflow.lsp.util.LanguageServerUtils;
import org.eclipse.lsp4j.CodeLens;
import org.eclipse.lsp4j.Command;
import org.eclipse.lsp4j.TextDocumentIdentifier;

import static nextflow.lsp.util.JsonUtils.asJson;

/**
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
public class ScriptCodeLensProvider implements CodeLensProvider {

    private static Logger log = Logger.getInstance();

    private ScriptView ast;

    public ScriptCodeLensProvider(ScriptView ast) {
        this.ast = ast;
    }

    /**
     * Get the list of code lenses available for a file.
     *
     * @param textDocument
     */
    @Override
    public List<CodeLens> codeLens(TextDocumentIdentifier textDocument) {
        var uri = URI.create(textDocument.getUri());
        var source = ast.getSource(uri);
        if( source == null )
            return List.of();

        // add "Preview DAG" code lens for each workflow
        var result = new ArrayList<CodeLens>();
        for( var decl : ast.getDeclarations(uri, Decl.class) ) {
            if( decl instanceof Decl.Workflow wn )
                addCodeLens(result, uri, source, decl, "Preview DAG", "nextflow.previewDag", wn.name().text());
            else if( decl instanceof Decl.UnnamedWorkflow )
                addCodeLens(result, uri, source, decl, "Preview DAG", "nextflow.previewDag", null);
        }

        // add "Preview config" code lens for each process
        for( var pn : ast.getDeclarations(uri, Decl.Process.class) )
            addCodeLens(result, uri, source, pn, "Preview config", "nextflow.previewConfig", pn.name().text());

        return result;
    }

    private static void addCodeLens(List<CodeLens> result, URI uri, SourceFile source, Decl decl, String title, String command, String name) {
        var range = LanguageServerUtils.toRange(source, decl.span());
        if( range == null )
            return;
        var arguments = List.of(asJson(uri.toString()), asJson(name));
        result.add(new CodeLens(range, new Command(title, command, arguments), null));
    }

    /**
     * Generate the DAG for a given workflow as a Mermaid diagram.
     *
     * @param documentUri
     * @param name the workflow name, or null for the entry workflow
     * @param direction
     * @param verbose
     */
    public Map<String,String> previewDag(String documentUri, String name, String direction, boolean verbose) {
        var uri = URI.create(documentUri);
        if( !ast.hasAST(uri) || ast.hasErrors(uri) )
            return Map.of("error", "DAG preview cannot be shown because the script has errors.");

        for( var decl : ast.getDeclarations(uri, Decl.class) ) {
            String workflowName;
            if( decl instanceof Decl.Workflow wn )
                workflowName = wn.name().text();
            else if( decl instanceof Decl.UnnamedWorkflow )
                workflowName = null;
            else
                continue;
            if( !Objects.equals(workflowName, name) )
                continue;
            var graph = new DataflowVisitor(uri, ast.getResolution(uri), verbose).visitWorkflow(decl);
            var result = new MermaidRenderer(direction, verbose).render(workflowName, graph);
            log.debug(result);
            return Map.of("result", result);
        }
        return null;
    }

}
