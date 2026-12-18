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
package nextflow.lsp.services.config;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;

import nextflow.lang.ast.ConfigStmt;
import nextflow.lang.ast.Expr;
import nextflow.lang.resolve.ConfigResolver;
import nextflow.lang.source.SourceFile;
import nextflow.lsp.ast.ConfigView;
import nextflow.lsp.services.LinkProvider;
import nextflow.lsp.util.LanguageServerUtils;
import org.eclipse.lsp4j.DocumentLink;
import org.eclipse.lsp4j.TextDocumentIdentifier;

/**
 * Provide the locations of links in a document.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
public class ConfigLinkProvider implements LinkProvider {

    private ConfigView ast;

    public ConfigLinkProvider(ConfigView ast) {
        this.ast = ast;
    }

    @Override
    public List<DocumentLink> documentLink(TextDocumentIdentifier textDocument) {
        var uri = URI.create(textDocument.getUri());
        var root = ast.getConfigFile(uri);
        if( root == null )
            return List.of();

        var result = new ArrayList<DocumentLink>();
        addLinks(uri, ast.getSource(uri), root.stmts(), result);
        return result;
    }

    private static void addLinks(URI uri, SourceFile source, List<ConfigStmt> stmts, List<DocumentLink> result) {
        for( var stmt : stmts ) {
            // TODO(java21): pattern switch
            if( stmt instanceof ConfigStmt.Include include && include.path() instanceof Expr.StrLit path ) {
                var target = ConfigResolver.includeUri(uri, path.value());
                var range = LanguageServerUtils.toRange(source, path.span());
                if( target != null && range != null )
                    result.add(new DocumentLink(range, target.toString()));
            }
            else if( stmt instanceof ConfigStmt.Scope scope ) {
                addLinks(uri, source, scope.body(), result);
            }
            else if( stmt instanceof ConfigStmt.Selector selector ) {
                addLinks(uri, source, selector.body(), result);
            }
        }
    }

}
