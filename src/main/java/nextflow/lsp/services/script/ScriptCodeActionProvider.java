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
import nextflow.lsp.services.CodeActionProvider;
import org.eclipse.lsp4j.CodeAction;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.TextDocumentIdentifier;

/**
 * Get the code actions available at a position, which is currently
 * only the config preview for a process invocation.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
public class ScriptCodeActionProvider implements CodeActionProvider {

    private ScriptView ast;

    public ScriptCodeActionProvider(ScriptView ast) {
        this.ast = ast;
    }

    @Override
    public List<CodeAction> codeAction(TextDocumentIdentifier textDocument, Range range) {
        // TODO(nf-lang migration): restored in phase L3
        return List.of();
    }

}
