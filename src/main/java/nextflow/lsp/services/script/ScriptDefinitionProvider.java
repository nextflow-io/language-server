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
import nextflow.lsp.services.DefinitionProvider;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.LocationLink;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.jsonrpc.messages.Either;

/**
 * Get the location of the definition of a symbol.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
public class ScriptDefinitionProvider implements DefinitionProvider {

    private ScriptView ast;

    public ScriptDefinitionProvider(ScriptView ast) {
        this.ast = ast;
    }

    @Override
    public Either<List<? extends Location>, List<? extends LocationLink>> definition(TextDocumentIdentifier textDocument, Position position) {
        // TODO(nf-lang migration): restored in phase L3
        return Either.forLeft(List.of());
    }

}
