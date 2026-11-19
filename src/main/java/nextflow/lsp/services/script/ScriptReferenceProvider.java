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
import nextflow.lsp.services.ReferenceProvider;
import nextflow.lsp.services.RenameProvider;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.WorkspaceEdit;
import org.eclipse.lsp4j.jsonrpc.CancelChecker;

/**
 * Find or rename all references of a symbol.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
public class ScriptReferenceProvider implements ReferenceProvider, RenameProvider {

    private ScriptView ast;

    private CancelChecker cancelChecker;

    public ScriptReferenceProvider(ScriptView ast, CancelChecker cancelChecker) {
        this.ast = ast;
        this.cancelChecker = cancelChecker;
    }

    @Override
    public List<? extends Location> references(TextDocumentIdentifier textDocument, Position position, boolean includeDeclaration) {
        // TODO(nf-lang migration): restored in phase L3
        return List.of();
    }

    @Override
    public WorkspaceEdit rename(TextDocumentIdentifier textDocument, Position position, String newName) {
        // TODO(nf-lang migration): restored in phase L3
        return null;
    }

}
