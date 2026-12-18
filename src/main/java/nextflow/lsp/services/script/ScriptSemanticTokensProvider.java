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
package nextflow.lsp.services.script;

import java.net.URI;
import java.util.List;
import java.util.function.Predicate;

import nextflow.lang.ast.Decl;
import nextflow.lang.ast.Expr;
import nextflow.lang.ast.Node;
import nextflow.lang.ast.Param;
import nextflow.lang.ast.Section;
import nextflow.lang.ast.Stmt;
import nextflow.lang.resolve.Resolution;
import nextflow.lang.resolve.Symbol;
import nextflow.lsp.ast.ScriptView;
import nextflow.lsp.services.SemanticTokensProvider;
import nextflow.lsp.services.SemanticTokensVisitor;
import nextflow.lsp.util.Logger;
import org.eclipse.lsp4j.SemanticTokens;
import org.eclipse.lsp4j.SemanticTokenTypes;
import org.eclipse.lsp4j.TextDocumentIdentifier;

/**
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
public class ScriptSemanticTokensProvider implements SemanticTokensProvider {

    private static Logger log = Logger.getInstance();

    private ScriptView ast;

    public ScriptSemanticTokensProvider(ScriptView ast) {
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
        var visitor = new Visitor(new SemanticTokensVisitor(ast.getSource(uri), resolution, hasTarget(uri), false), resolution);
        for( var decl : ast.getScriptFile(uri).decls() )
            visitor.visitDecl(decl);
        return visitor.tok.getTokens();
    }

    /**
     * Get whether a call has a method target, in a typed script without
     * errors, or null otherwise.
     */
    private Predicate<Node> hasTarget(URI uri) {
        var module = ast.getModule(uri);
        var analysis = ast.getAnalysis(uri);
        if( ast.getTyping(uri) == null || analysis == null )
            return null;
        return (node) -> {
            try {
                return analysis.methodTarget(module, node) != null;
            }
            catch( RuntimeException e ) {
                return false;
            }
        };
    }

    private static class Visitor {

        private final SemanticTokensVisitor tok;

        private final Resolution resolution;

        Visitor(SemanticTokensVisitor tok, Resolution resolution) {
            this.tok = tok;
            this.resolution = resolution;
        }

        void visitDecl(Decl node) {
            // TODO(java21): pattern switch
            if( node instanceof Decl.FeatureFlag ff )
                tok.visit(ff.value());
            else if( node instanceof Decl.Include include )
                visitInclude(include);
            else if( node instanceof Decl.Params params )
                tok.visitParams(params.params());
            else if( node instanceof Decl.Function fn ) {
                tok.visitParams(fn.params());
                tok.visit(fn.body());
            }
            else if( node instanceof Decl.Process process ) {
                process.directives().forEach(tok::visit);
                visitInputs(process.input());
                tok.visit(process.stage());
                visitOutputs(process.output());
                tok.visit(process.topic());
                tok.visit(process.when());
                tok.visit(process.body());
                tok.visit(process.stub());
            }
            else if( node instanceof Decl.Agent agent ) {
                agent.directives().forEach(tok::visit);
                visitInputs(agent.input());
                visitOutputs(agent.output());
                tok.visit(agent.prompt());
            }
            else if( node instanceof Decl.Workflow workflow ) {
                if( workflow.take() != null )
                    tok.visitParams(workflow.take().params());
                tok.visit(workflow.main());
                visitEmits(workflow.emit());
            }
            else if( node instanceof Decl.UnnamedWorkflow workflow ) {
                tok.visit(workflow.main());
                visitPublish(workflow.publish());
                tok.visit(workflow.onComplete());
                tok.visit(workflow.onError());
            }
            else if( node instanceof Decl.Snippet snippet )
                tok.visit(snippet.body());
            else if( node instanceof Decl.EnumType et ) {
                for( var constant : et.constants() )
                    tok.append(constant.name(), SemanticTokenTypes.EnumMember);
            }
            else if( node instanceof Decl.Output output ) {
                for( var wo : output.outputs() )
                    visitOutputTarget(wo);
            }
        }

        private void visitInclude(Decl.Include node) {
            for( var entry : node.names() ) {
                var type = resolution != null && resolution.refs().get(entry) instanceof Symbol.TopLevel tl && tl.isType()
                    ? SemanticTokenTypes.Type
                    : SemanticTokenTypes.Function;
                tok.append(entry.name(), type);
                tok.append(entry.alias(), type);
            }
        }

        private void visitInputs(Section.Inputs node) {
            if( node instanceof Section.Input input ) {
                for( var decl : input.inputs() ) {
                    if( decl instanceof Param p )
                        tok.visitParams(List.of(p));
                    else if( decl instanceof Section.Destructure d )
                        tok.visitParams(d.fields());
                }
            }
            else {
                tok.visit(node);
            }
        }

        private void visitOutputs(Section.Output node) {
            if( node instanceof Section.OutputNamed outputs ) {
                for( var output : outputs.outputs() ) {
                    tok.append(output.name(), SemanticTokenTypes.Variable);
                    if( !isBare(output) )
                        tok.visit(output.value());
                }
            }
            else {
                tok.visit(node);
            }
        }

        /**
         * A single emit of a variable is the variable, an emit among
         * several is a parameter.
         */
        private void visitEmits(Section.Emit node) {
            if( !(node instanceof Section.EmitNamed emits) ) {
                tok.visit(node);
                return;
            }
            var outputs = emits.outputs();
            for( var output : outputs ) {
                if( isBare(output) && outputs.size() == 1 ) {
                    tok.visit(output.value());
                    continue;
                }
                tok.append(output.name(), SemanticTokenTypes.Parameter);
                if( !isBare(output) )
                    tok.visit(output.value());
            }
        }

        private void visitPublish(Section.Publish node) {
            if( node == null )
                return;
            for( var output : node.outputs() ) {
                tok.append(output.name(), SemanticTokenTypes.Variable);
                tok.visit(output.value());
            }
        }

        /**
         * Check whether an output is a variable by itself, without a
         * name of its own.
         */
        private static boolean isBare(Param param) {
            return param.value() == null || param.value().span().equals(param.name().span());
        }

        private void visitOutputTarget(Decl.WorkflowOutput node) {
            tok.append(node.name(), SemanticTokenTypes.Parameter);
            if( node.body() == null )
                return;
            for( var stmt : node.body().stmts() ) {
                if( !(stmt instanceof Stmt.ExprStmt es) || !(es.expr() instanceof Expr.Call call) || call.receiver() != null )
                    continue;
                tok.append(call.name(), SemanticTokenTypes.Function);
                call.args().forEach(tok::visit);
                tok.visit(call.trailing());
            }
        }

    }

}
