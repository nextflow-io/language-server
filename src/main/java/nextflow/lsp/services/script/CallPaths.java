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
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import nextflow.lang.ast.Decl;
import nextflow.lang.ast.Expr;
import nextflow.lsp.ast.Definition;
import nextflow.lsp.ast.Definitions;
import nextflow.lsp.ast.Located;
import nextflow.lsp.ast.ScriptView;

/**
 * Determine the fully qualified names under which a process is invoked.
 *
 * At runtime a process is renamed with the chain of enclosing workflow names,
 * and `withName` selectors are matched against that name as well as the
 * process name. The entry workflow is unnamed, so it contributes no prefix.
 * See BindableDef.invoke_a in the Nextflow runtime.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
class CallPaths {

    private static final String SCOPE_SEP = ":";

    private final ScriptView ast;

    /** Guards against a cycle in the call graph, which Nextflow rejects anyway. */
    private final Deque<Located<Decl>> stack = new ArrayDeque<>();

    private final Set<String> names = new LinkedHashSet<>();

    private Expr.Call target;

    CallPaths(ScriptView ast) {
        this.ast = ast;
    }

    /**
     * Get the qualified names of a specific process invocation.
     *
     * @param call
     */
    List<String> namesOf(Expr.Call call) {
        this.target = call;
        for( var uri : ast.getUris() ) {
            for( var decl : ast.getDeclarations(uri, Decl.class) ) {
                if( decl instanceof Decl.UnnamedWorkflow || decl instanceof Decl.Snippet )
                    walk(uri, decl, "");
            }
        }
        return List.copyOf(names);
    }

    private void walk(URI uri, Decl decl, String prefix) {
        var located = new Located<Decl>(uri, decl);
        if( stack.contains(located) )
            return;
        stack.push(located);
        for( var call : OutgoingCalls.of(decl) ) {
            // the name at the call site is the include alias, which is what
            // the runtime uses to build the qualified name
            var name = call.name().text();
            var qualifiedName = prefix.isEmpty() ? name : prefix + SCOPE_SEP + name;
            if( !(Definitions.of(ast, uri, call) instanceof Definition.Source callee) )
                continue;
            if( callee.node() instanceof Decl.Workflow wn )
                walk(callee.uri(), wn, qualifiedName);
            else if( callee.node() instanceof Decl.Process && call == target )
                names.add(qualifiedName);
        }
        stack.pop();
    }

}
