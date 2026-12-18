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
import java.util.LinkedHashMap;
import java.util.List;

import nextflow.lang.ast.Decl;
import nextflow.lang.ast.Node;
import nextflow.lsp.ast.Definition;
import nextflow.lsp.ast.Definitions;
import nextflow.lsp.ast.Located;
import nextflow.lsp.ast.References;
import nextflow.lsp.ast.ScriptView;
import nextflow.lsp.services.ReferenceProvider;
import nextflow.lsp.services.RenameProvider;
import nextflow.lsp.util.LanguageServerUtils;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.TextEdit;
import org.eclipse.lsp4j.WorkspaceEdit;
import org.eclipse.lsp4j.jsonrpc.CancelChecker;

/**
 * Find or rename all references of a symbol.
 *
 * A name that is an include alias refers to its declaration only in
 * the including script, so the references of an alias are those in that
 * script, and renaming it renames only the alias.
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
        var uri = URI.create(textDocument.getUri());
        var target = target(uri, position);
        if( target == null )
            return List.of();

        var result = new ArrayList<Location>();
        for( var ref : references(uri, target, includeDeclaration) ) {
            var location = LanguageServerUtils.toLocation(ref.uri(), ast.getSource(ref.uri()), ref.node().span());
            if( location != null )
                result.add(location);
        }
        return result;
    }

    @Override
    public WorkspaceEdit rename(TextDocumentIdentifier textDocument, Position position, String newName) {
        var uri = URI.create(textDocument.getUri());
        var target = target(uri, position);
        if( target == null )
            return null;

        // built-in names can't be renamed
        if( !(target.definition() instanceof Definition.Source source) || source.name() == null )
            return null;

        // record fields and params are also named where they are given
        // (record() arguments, config files, the command line)
        var parent = ast.getParent(source.uri(), source.node());
        if( parent instanceof Decl.RecordType || parent instanceof Decl.Params )
            return null;

        var changes = new LinkedHashMap<String,List<TextEdit>>();
        for( var ref : references(uri, target, true) ) {
            var edit = getTextEdit(ref, target.name(), newName);
            if( edit != null )
                changes.computeIfAbsent(ref.uri().toString(), (k) -> new ArrayList<>()).add(edit);
        }
        return new WorkspaceEdit(changes);
    }

    private record Target(Definition definition, String name, boolean isAlias) {}

    private Target target(URI uri, Position position) {
        var offsetNode = ast.getNodeAtPosition(uri, position);
        if( offsetNode == null )
            return null;
        var offset = LanguageServerUtils.toOffset(ast.getSource(uri), position);
        var name = References.referenceName(offsetNode, offset);
        if( name == null || name.isMissing() )
            return null;
        var definition = Definitions.of(ast, uri, offsetNode);
        if( definition == null )
            return null;
        var isAlias = definition instanceof Definition.Source source
            && source.name() != null
            && !name.text().equals(source.name().text());
        return new Target(definition, name.text(), isAlias);
    }

    private List<Located<Node>> references(URI uri, Target target, boolean includeDeclaration) {
        var result = References.find(ast, target.definition(), includeDeclaration, cancelChecker);
        if( !target.isAlias() )
            return result;
        return result.stream()
            .filter(ref -> uri.equals(ref.uri()) && isSameAlias(ref.node(), target.name()))
            .toList();
    }

    private static boolean isSameAlias(Node node, String alias) {
        if( node instanceof Decl.IncludeName in )
            return in.alias() != null && alias.equals(in.alias().text());
        var name = References.referenceName(node, -1);
        return name != null && alias.equals(name.text());
    }

    private TextEdit getTextEdit(Located<Node> ref, String oldName, String newName) {
        var node = ref.node();
        var name = node instanceof Decl.IncludeName in && !in.name().text().equals(oldName)
            ? in.alias()
            : References.referenceName(node, 0);
        if( name == null || !name.text().equals(oldName) )
            return null;
        var range = LanguageServerUtils.toRange(ast.getSource(ref.uri()), name.span());
        return range != null ? new TextEdit(range, newName) : null;
    }

}
