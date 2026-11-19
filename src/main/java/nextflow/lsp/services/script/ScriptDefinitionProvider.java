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
import java.util.List;

import nextflow.lsp.ast.Definition;
import nextflow.lsp.ast.Definitions;
import nextflow.lsp.ast.ScriptView;
import nextflow.lsp.services.DefinitionProvider;
import nextflow.lsp.util.LanguageServerUtils;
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
        var uri = URI.create(textDocument.getUri());
        var offsetNode = ast.getNodeAtPosition(uri, position);
        if( offsetNode == null )
            return Either.forLeft(List.of());

        // built-in definitions have no location
        if( !(Definitions.of(ast, uri, offsetNode) instanceof Definition.Source source) )
            return Either.forLeft(List.of());

        var defSource = ast.getSource(source.uri());
        if( defSource == null )
            return Either.forLeft(List.of());
        var location = LanguageServerUtils.toLocation(source.uri(), defSource, source.node().span());
        return Either.forLeft(location != null ? List.of(location) : List.of());
    }

}
