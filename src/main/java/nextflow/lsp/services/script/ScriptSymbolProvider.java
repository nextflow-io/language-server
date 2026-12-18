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

import nextflow.lang.ast.Decl;
import nextflow.lang.ast.Name;
import nextflow.lang.source.SourceFile;
import nextflow.lsp.ast.ScriptView;
import nextflow.lsp.services.SymbolProvider;
import nextflow.lsp.util.LanguageServerUtils;
import org.eclipse.lsp4j.DocumentSymbol;
import org.eclipse.lsp4j.SymbolInformation;
import org.eclipse.lsp4j.SymbolKind;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.WorkspaceSymbol;
import org.eclipse.lsp4j.jsonrpc.CancelChecker;
import org.eclipse.lsp4j.jsonrpc.messages.Either;

/**
 * Provide the set of document symbols for a source file,
 * which can be used for efficient lookup and traversal.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
public class ScriptSymbolProvider implements SymbolProvider {

    private ScriptView ast;

    private CancelChecker cancelChecker;

    public ScriptSymbolProvider(ScriptView ast) {
        this(ast, () -> {});
    }

    public ScriptSymbolProvider(ScriptView ast, CancelChecker cancelChecker) {
        this.ast = ast;
        this.cancelChecker = cancelChecker;
    }

    @Override
    public List<Either<SymbolInformation, DocumentSymbol>> documentSymbol(TextDocumentIdentifier textDocument) {
        var uri = URI.create(textDocument.getUri());
        var source = ast.getSource(uri);
        if( source == null )
            return List.of();

        var result = new ArrayList<Either<SymbolInformation, DocumentSymbol>>();
        for( var decl : ast.getDeclarations(uri, Decl.class) ) {
            var name = getSymbolName(decl);
            var range = LanguageServerUtils.toRange(source, decl.span());
            if( name != null && range != null )
                result.add(Either.forRight(new DocumentSymbol(name, getSymbolKind(decl), range, range)));
        }
        return result;
    }

    @Override
    public List<? extends WorkspaceSymbol> symbol(String query) {
        var result = new ArrayList<WorkspaceSymbol>();
        for( var uri : ast.getUris() ) {
            cancelChecker.checkCanceled();
            var source = ast.getSource(uri);
            for( var decl : ast.getDeclarations(uri, Decl.class) )
                addWorkspaceSymbol(uri, source, decl, query, result);
        }
        return result;
    }

    private void addWorkspaceSymbol(URI uri, SourceFile source, Decl decl, String query, List<WorkspaceSymbol> result) {
        var name = getSymbolName(decl);
        if( name == null || !name.toLowerCase().contains(query.toLowerCase()) )
            return;
        var location = LanguageServerUtils.toLocation(uri, source, decl.span());
        if( location == null )
            return;
        result.add(new WorkspaceSymbol(name, getSymbolKind(decl), Either.forLeft(location)));
    }

    private static String getSymbolName(Decl decl) {
        if( decl instanceof Decl.UnnamedWorkflow )
            return "workflow <entry>";
        var name = getName(decl);
        if( name == null || name.isMissing() )
            return null;
        if( decl instanceof Decl.RecordType )
            return "record " + name.text();
        if( decl instanceof Decl.EnumType )
            return "enum " + name.text();
        if( decl instanceof Decl.Function )
            return "function " + name.text();
        if( decl instanceof Decl.Process )
            return "process " + name.text();
        return "workflow " + name.text();
    }

    private static Name getName(Decl decl) {
        // TODO(java21): pattern switch
        if( decl instanceof Decl.RecordType rt )
            return rt.name();
        if( decl instanceof Decl.EnumType et )
            return et.name();
        if( decl instanceof Decl.Function fn )
            return fn.name();
        if( decl instanceof Decl.Process pn )
            return pn.name();
        if( decl instanceof Decl.Workflow wn )
            return wn.name();
        return null;
    }

    private static SymbolKind getSymbolKind(Decl decl) {
        if( decl instanceof Decl.RecordType )
            return SymbolKind.Struct;
        if( decl instanceof Decl.EnumType )
            return SymbolKind.Enum;
        return SymbolKind.Function;
    }

}
