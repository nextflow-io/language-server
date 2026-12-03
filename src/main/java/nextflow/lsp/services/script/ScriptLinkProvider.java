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

import nextflow.lang.resolve.IncludePaths;
import nextflow.lsp.ast.ScriptView;
import nextflow.lsp.services.LinkProvider;
import nextflow.lsp.util.LanguageServerUtils;
import org.eclipse.lsp4j.DocumentLink;
import org.eclipse.lsp4j.TextDocumentIdentifier;

/**
 * Provide the locations of links in a document.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
public class ScriptLinkProvider implements LinkProvider {

    private ScriptView ast;

    public ScriptLinkProvider(ScriptView ast) {
        this.ast = ast;
    }

    @Override
    public List<DocumentLink> documentLink(TextDocumentIdentifier textDocument) {
        var uri = URI.create(textDocument.getUri());
        var source = ast.getSource(uri);
        if( source == null )
            return List.of();

        var result = new ArrayList<DocumentLink>();
        for( var node : ast.getIncludes(uri) ) {
            if( node.source() == null )
                continue;
            var includeSource = node.source().value();
            if( includeSource.startsWith("plugin/") )
                continue;
            URI includeUri;
            try {
                includeUri = IncludePaths.getIncludeUri(uri, includeSource, ast.getProjectDir());
            }
            catch( Exception e ) {
                // an invalid module reference is reported by the include resolver
                continue;
            }
            var range = LanguageServerUtils.toRange(source, node.source().span());
            if( includeUri != null && range != null )
                result.add(new DocumentLink(range, includeUri.toString()));
        }
        return result;
    }

}
