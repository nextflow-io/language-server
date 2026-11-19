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

import java.util.List;

import nextflow.lsp.ast.ScriptView;
import nextflow.lsp.services.CallHierarchyProvider;
import org.eclipse.lsp4j.CallHierarchyIncomingCall;
import org.eclipse.lsp4j.CallHierarchyItem;
import org.eclipse.lsp4j.CallHierarchyOutgoingCall;
import org.eclipse.lsp4j.Position;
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

    @Override
    public List<CallHierarchyItem> prepare(TextDocumentIdentifier textDocument, Position position) {
        // TODO(nf-lang migration): restored in phase L3
        return List.of();
    }

    @Override
    public List<CallHierarchyIncomingCall> incomingCalls(CallHierarchyItem item) {
        // TODO(nf-lang migration): restored in phase L3
        return List.of();
    }

    @Override
    public List<CallHierarchyOutgoingCall> outgoingCalls(CallHierarchyItem item) {
        // TODO(nf-lang migration): restored in phase L3
        return List.of();
    }

}
