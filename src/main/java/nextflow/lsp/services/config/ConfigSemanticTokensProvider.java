/*
 * Copyright 2024-2026, Seqera Labs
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
import java.util.function.Predicate;

import nextflow.config.spec.SpecNode;
import nextflow.lang.ast.ConfigStmt;
import nextflow.lang.ast.Expr;
import nextflow.lang.ast.Node;
import nextflow.lang.resolve.Resolution;
import nextflow.lang.resolve.Symbol;
import nextflow.lang.types.ConfigTypes;
import nextflow.lang.types.Stdlib;
import nextflow.lsp.ast.ConfigView;
import nextflow.lsp.services.SemanticTokensProvider;
import nextflow.lsp.services.SemanticTokensVisitor;
import nextflow.lsp.util.Logger;
import org.eclipse.lsp4j.SemanticTokens;
import org.eclipse.lsp4j.TextDocumentIdentifier;

/**
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
public class ConfigSemanticTokensProvider implements SemanticTokensProvider {

    private static final Stdlib STDLIB = Stdlib.standard();

    private static Logger log = Logger.getInstance();

    private ConfigView ast;

    public ConfigSemanticTokensProvider(ConfigView ast) {
        this.ast = ast;
    }

    @Override
    public SemanticTokens semanticTokensFull(TextDocumentIdentifier textDocument) {
        if( ast == null ) {
            log.error("ast cache is empty while providing semantic tokens");
            return null;
        }

        var uri = URI.create(textDocument.getUri());
        if( !ast.hasAST(uri) )
            return null;

        var resolution = ast.getResolution(uri);
        var visitor = new Visitor(ast.getSpec(uri));
        visitor.tok = new SemanticTokensVisitor(ast.getSource(uri), resolution, hasTarget(uri, resolution, visitor), true);
        visitor.visit(ast.getConfigFile(uri).stmts());
        return visitor.tok.getTokens();
    }

    /**
     * Get whether a method call has a target: whether it is in the value
     * of a setting whose type is checked, and the type of its receiver has
     * a method with its name.
     */
    private Predicate<Node> hasTarget(URI uri, Resolution resolution, Visitor visitor) {
        if( resolution == null )
            return null;
        var types = new ConfigTypes(STDLIB, ast.getConfigModule(uri), resolution, (ident) -> ast.getParams(uri));
        return (node) -> {
            if( !visitor.checked || !(node instanceof Expr.Call call) || call.receiver() == null )
                return false;
            if( resolution.refs().get(call.receiver()) instanceof Symbol.Builtin b && b.type() != null )
                return false;
            try {
                var decl = STDLIB.declOf(types.typeOf(call.receiver()));
                return decl != null && !decl.findMethods(call.name().text()).isEmpty();
            }
            catch( RuntimeException e ) {
                return false;
            }
        };
    }

    private static class Visitor {

        private final SpecNode.Scope spec;

        private final List<String> scopes = new ArrayList<>();

        private SemanticTokensVisitor tok;

        // whether the setting being visited is a param or a config option
        // other than `process.ext.*`, whose value is type-checked
        private boolean checked;

        Visitor(SpecNode.Scope spec) {
            this.spec = spec;
        }

        void visit(List<ConfigStmt> stmts) {
            for( var stmt : stmts ) {
                // TODO(java21): pattern switch
                if( stmt instanceof ConfigStmt.Assign assign ) {
                    checked = isChecked(assign);
                    tok.visit(assign.value());
                    checked = false;
                }
                else if( stmt instanceof ConfigStmt.Include include ) {
                    tok.visit(include.path());
                }
                else if( stmt instanceof ConfigStmt.Scope scope ) {
                    scopes.add(scope.name().text());
                    visit(scope.body());
                    scopes.remove(scopes.size() - 1);
                }
                else if( stmt instanceof ConfigStmt.Selector selector ) {
                    visit(selector.body());
                }
            }
        }

        private boolean isChecked(ConfigStmt.Assign node) {
            var names = new ArrayList<>(scopes);
            if( names.size() >= 2 && "profiles".equals(names.get(0)) )
                names.subList(0, 2).clear();
            for( var name : node.path() )
                names.add(name.text());
            if( "params".equals(names.get(0)) )
                return true;
            if( String.join(".", names).startsWith("process.ext.") )
                return false;
            return spec != null && spec.getOption(names) != null;
        }

    }

}
