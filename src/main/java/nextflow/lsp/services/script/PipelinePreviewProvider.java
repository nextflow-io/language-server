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

import nextflow.lsp.ast.ScriptView;
import nextflow.lsp.services.script.dag.PipelineGraph;
import nextflow.lsp.services.script.dag.PipelineGraphBuilder;
import org.eclipse.lsp4j.jsonrpc.CancelChecker;

/**
 * Provide the process graph of a workflow, across all the scripts that it
 * includes.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
public class PipelinePreviewProvider {

    /**
     * The response of the preview, which has either a result or an error.
     */
    public static record Response(PipelineGraph result, String error) {}

    private ScriptView ast;

    private CancelChecker cancelChecker;

    public PipelinePreviewProvider(ScriptView ast, CancelChecker cancelChecker) {
        this.ast = ast;
        this.cancelChecker = cancelChecker;
    }

    /**
     * Preview the process graph of a workflow.
     *
     * @param documentUri
     * @param name          the workflow name, or null for the entry workflow
     */
    public Response previewPipeline(String documentUri, String name) {
        var uri = URI.create(documentUri);
        if( !ast.hasAST(uri) || ast.hasErrors(uri) )
            return new Response(null, "Pipeline preview cannot be shown because the script has errors.");

        return ast.getWorkflowNodes(uri).stream()
            .filter(wn -> wn.isEntry() ? name == null : wn.getName().equals(name))
            .findFirst()
            .map(wn -> new Response(new PipelineGraphBuilder(ast, cancelChecker).build(wn), null))
            .orElseGet(() -> new Response(null, name != null
                ? "Workflow '" + name + "' was not found."
                : "The script has no entry workflow."));
    }

}
