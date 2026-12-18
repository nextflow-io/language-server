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

import java.util.ArrayList;
import java.util.List;

import nextflow.lang.ast.Decl;
import nextflow.lang.ast.Expr;
import nextflow.lang.ast.Node;
import nextflow.lang.ast.Nodes;

/**
 * Query the calls on a plain name made by a workflow, process, or
 * function, such as calls of processes, workflows and functions.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
class OutgoingCalls {

    /**
     * Check whether a declaration can be called.
     *
     * @param node
     */
    static boolean isCallable(Node node) {
        return node instanceof Decl.Function
            || node instanceof Decl.Process
            || node instanceof Decl.Workflow
            || node instanceof Decl.UnnamedWorkflow
            || node instanceof Decl.Snippet
            || node instanceof Decl.Agent;
    }

    /**
     * Get the calls on a plain name in the body of a declaration, in
     * source order.
     *
     * @param decl
     */
    static List<Expr.Call> of(Decl decl) {
        var result = new ArrayList<Expr.Call>();
        var body = body(decl);
        if( body == null )
            return result;
        Nodes.walk(body, (node) -> {
            if( node instanceof Expr.Call call && call.receiver() == null && !call.name().isMissing() )
                result.add(call);
            return true;
        });
        return result;
    }

    private static Node body(Decl decl) {
        // TODO(java21): pattern switch
        if( decl instanceof Decl.Function d )
            return d.body();
        if( decl instanceof Decl.Process d )
            return d.body();
        if( decl instanceof Decl.Workflow d )
            return d.main();
        if( decl instanceof Decl.UnnamedWorkflow d )
            return d.main();
        if( decl instanceof Decl.Snippet d )
            return d.body();
        if( decl instanceof Decl.Agent d )
            return d.prompt();
        return null;
    }

}
