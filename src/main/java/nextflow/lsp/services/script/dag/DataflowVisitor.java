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
package nextflow.lsp.services.script.dag;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Stack;
import java.util.stream.Collectors;

import nextflow.lang.ast.Arg;
import nextflow.lang.ast.Block;
import nextflow.lang.ast.Decl;
import nextflow.lang.ast.Directive;
import nextflow.lang.ast.Expr;
import nextflow.lang.ast.Param;
import nextflow.lang.ast.Section;
import nextflow.lang.ast.Stmt;
import nextflow.lang.resolve.Resolution;
import nextflow.lang.resolve.Symbol;

/**
 * Build the dataflow graph of a workflow.
 *
 * Variables are tracked by name, with the block scoping of
 * {@link VariableContext}. Closures are skipped, since they
 * cannot contain dataflow logic.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 * @author Erik Danielsson <danielsson.erik.0@gmail.com>
 */
public class DataflowVisitor {

    private URI uri;

    private Resolution resolution;

    private boolean verbose;

    private Stack<Set<Node>> stackPreds = new Stack<>();

    private VariableContext vc = new VariableContext();

    private Graph current;

    private boolean inEntry;

    /**
     * @param uri the file of the workflow
     * @param resolution the resolved names of the file
     * @param verbose
     */
    public DataflowVisitor(URI uri, Resolution resolution, boolean verbose) {
        this.uri = uri;
        this.resolution = resolution;
        this.verbose = verbose;

        stackPreds.push(new HashSet<>());
    }

    /**
     * Build the graph of a named or entry workflow.
     *
     * @param decl
     */
    public Graph visitWorkflow(Decl decl) {
        current = new Graph();
        if( decl instanceof Decl.Workflow wn ) {
            if( wn.take() != null )
                visitWorkflowTakes(wn.take().params(), current.inputs);
            if( wn.main() != null )
                visitBlock(wn.main().body());
            if( wn.emit() instanceof Section.EmitValue ev )
                visitWorkflowOutput(ev.value(), current.outputs);
            else if( wn.emit() instanceof Section.EmitNamed en )
                visitWorkflowOutputs(en.outputs(), current.outputs);
        }
        else if( decl instanceof Decl.UnnamedWorkflow wn ) {
            inEntry = true;
            if( wn.main() != null )
                visitBlock(wn.main().body());
            if( wn.publish() != null )
                visitWorkflowOutputs(wn.publish().outputs(), current.outputs);
        }
        var result = current;
        inEntry = false;
        current = null;
        return result;
    }

    private void visitWorkflowTakes(List<Param> takes, Map<String,Node> result) {
        for( var take : takes ) {
            var name = take.name().text();
            var dn = addNode(name, Node.Type.NAME, uri);
            dn.verbose = false;
            vc.putSymbol(name, dn);
            result.put(name, dn);
        }
    }

    private void visitWorkflowOutput(Expr emit, Map<String,Node> result) {
        String name;
        if( emit instanceof Expr.Ident ve ) {
            name = ve.name();
        }
        else {
            name = "$out";
            visitAssignment(Set.of(name), emit, false);
        }
        putOutput(name, result);
    }

    private void visitWorkflowOutputs(List<Param> outputs, Map<String,Node> result) {
        for( var output : outputs ) {
            var name = output.name().text();
            if( !isBareName(output) )
                visitAssignment(Set.of(name), output.value(), false);
            putOutput(name, result);
        }
    }

    /**
     * Check whether a named output is written as a bare name, which
     * refers to the variable of that name.
     *
     * @param output
     */
    private static boolean isBareName(Param output) {
        return output.value() instanceof Expr.Ident ident
            && ident.span().equals(output.name().span());
    }

    private void putOutput(String name, Map<String,Node> result) {
        var dn = getSymbol(name);
        if( dn == null ) {
            System.err.println("missing output: " + name);
            return;
        }
        dn.verbose = false;
        result.put(name, dn);
    }

    // statements

    private void visitBlock(Block block) {
        for( var stmt : block.stmts() )
            visitStmt(stmt);
    }

    private void visitStmt(Stmt stmt) {
        // TODO(java21): pattern switch
        if( stmt instanceof Stmt.ExprStmt s )
            visitExpr(s.expr());
        else if( stmt instanceof Stmt.VarDecl s )
            visitVarDecl(s);
        else if( stmt instanceof Stmt.Assign s )
            visitAssignment(getAssignmentTargets(s.target()), s.value(), false);
        else if( stmt instanceof Stmt.MultiAssign s )
            visitAssignment(s.targets().stream().map(Expr.Ident::name).collect(Collectors.toSet()), s.value(), false);
        else if( stmt instanceof Stmt.If s )
            visitIfElse(s);
        else if( stmt instanceof Stmt.Return s )
            visitExpr(s.value());
        else if( stmt instanceof Stmt.Throw s )
            visitExpr(s.value());
        else if( stmt instanceof Stmt.Assert s ) {
            visitExpr(s.cond());
            visitExpr(s.message());
        }
        else if( stmt instanceof Stmt.Try s ) {
            visitBlock(s.body());
            for( var c : s.catches() )
                visitBlock(c.body());
        }
        else if( stmt instanceof Stmt.Labeled s )
            visitStmt(s.stmt());
    }

    private void visitVarDecl(Stmt.VarDecl node) {
        var names = node.tuple()
            ? node.names().stream().map(p -> p.name().text()).collect(Collectors.toSet())
            : Set.of(node.names().get(0).name().text());
        visitAssignment(names, node.init(), true);
    }

    private void visitIfElse(Stmt.If node) {
        // visit the conditional expression
        var controlPreds = visitWithPreds(node.cond());
        var controlDn = current.addNode("", Node.Type.CONTROL, null, controlPreds);

        // visit the if branch
        vc.pushScope();
        current.pushSubgraph(controlDn);
        visitWithPreds(node.then());
        var ifSubgraph = current.popSubgraph();
        var ifScope = vc.popScope();

        // visit the else branch
        Subgraph elseSubgraph;
        Map<String,Variable> elseScope;

        if( !isEmpty(node.orElse()) ) {
            vc.pushScope();
            current.pushSubgraph(controlDn);
            visitWithPreds(node.orElse());
            elseSubgraph = current.popSubgraph();
            elseScope = vc.popScope();
        }
        else {
            // if there is no else branch, then the set of active symbols
            // after the if statement is the union of the active symbols
            // from before the if and the active symbols in the if
            elseSubgraph = null;
            elseScope = vc.peekScope();
        }

        // apply variables from if and else scopes to current scope
        var outputs = vc.mergeConditionalScopes(ifScope, elseScope);

        for( var name : outputs ) {
            var preds = vc.getSymbolPreds(name);
            if( preds.size() > 1 ) {
                var dn = current.addNode(name, Node.Type.NAME, null, preds);
                vc.putSymbol(name, dn);
            }
        }

        // hide if-else statement if both subgraphs are empty
        if( !verbose && ifSubgraph.isVerbose() && (elseSubgraph == null || elseSubgraph.isVerbose()) ) {
            controlDn.verbose = true;
            for( var name : outputs )
                getSymbol(name).preds.addAll(controlPreds);
        }
    }

    private static boolean isEmpty(Stmt.ElseBranch node) {
        return node == null || (node instanceof Block b && b.stmts().isEmpty());
    }

    private void visitAssignment(Set<String> targets, Expr value, boolean isLocal) {
        var preds = visitWithPreds(value);
        for( var name : targets ) {
            var dn = addNode(name, Node.Type.NAME, null, preds);
            vc.putSymbol(name, dn, isLocal);
        }
    }

    private static Set<String> getAssignmentTargets(Expr node) {
        var target = getAssignmentTarget(node);
        return target != null ? Set.of(target.name()) : Set.of();
    }

    private static Expr.Ident getAssignmentTarget(Expr node) {
        // e.g. v = 123
        if( node instanceof Expr.Ident ve )
            return ve;
        // e.g. obj.prop = 123
        if( node instanceof Expr.Property pe )
            return getAssignmentTarget(pe.receiver());
        // e.g. list[1] = 123 OR map['a'] = 123
        if( node instanceof Expr.Index ie )
            return getAssignmentTarget(ie.receiver());
        return null;
    }

    // expressions

    private void visitExpr(Expr node) {
        if( node == null )
            return;
        // TODO(java21): pattern switch
        if( node instanceof Expr.Call call )
            visitCall(call);
        else if( node instanceof Expr.Property pe )
            visitProperty(pe);
        else if( node instanceof Expr.Ident ve )
            visitIdent(ve);
        else if( node instanceof Expr.Binary be )
            visitBinary(be);
        else if( node instanceof Expr.Ternary te )
            visitTernary(te.cond(), te.then(), te.orElse());
        else if( node instanceof Expr.Closure ) {
            // skip closures since they can't contain dataflow logic
        }
        else if( node instanceof Expr.Invoke ie ) {
            visitExpr(ie.target());
            visitArgs(ie.args());
        }
        else if( node instanceof Expr.Paren pe )
            visitExpr(pe.expr());
        else if( node instanceof Expr.ListLit le )
            le.elements().forEach(this::visitExpr);
        else if( node instanceof Expr.MapLit me ) {
            for( var entry : me.entries() ) {
                visitExpr(entry.key());
                visitExpr(entry.value());
            }
        }
        else if( node instanceof Expr.InterpStr se ) {
            for( var part : se.parts() ) {
                if( part instanceof Expr.Interp interp )
                    visitExpr(interp.expr());
            }
        }
        else if( node instanceof Expr.Index ie ) {
            visitExpr(ie.receiver());
            visitExpr(ie.index());
        }
        else if( node instanceof Expr.Unary ue )
            visitExpr(ue.operand());
        else if( node instanceof Expr.Cast ce )
            visitExpr(ce.expr());
        else if( node instanceof Expr.InstanceOf ie )
            visitExpr(ie.expr());
        else if( node instanceof Expr.New ne )
            visitArgs(ne.args());
    }

    /**
     * Visit the arguments of a call, named arguments first (as the
     * former Groovy AST ordered them).
     *
     * @param args
     */
    private void visitArgs(List<Arg> args) {
        for( var arg : args ) {
            if( arg instanceof Expr.NamedArg na )
                visitExpr(na.value());
        }
        for( var arg : args ) {
            if( arg instanceof Expr expr )
                visitExpr(expr);
        }
    }

    private void visitCall(Expr.Call node) {
        var name = node.name().text();
        if( "set".equals(name) && node.receiver() != null ) {
            var target = setTarget(node);
            if( target != null ) {
                visitAssignment(Set.of(target.name()), node.receiver(), false);
                return;
            }
        }

        if( node.receiver() == null && isCallable(resolution.refs().get(node)) ) {
            var preds = visitWithPreds(node.args());
            var dn = addNode(name, Node.Type.OPERATOR, uriOf(resolution.refs().get(node)), preds);
            vc.putSymbol(name, dn);
            return;
        }

        visitExpr(node.receiver());
        visitArgs(node.args());
    }

    /**
     * Get the variable assigned by `set { v }`, or null.
     *
     * @param node
     */
    private static Expr.Ident setTarget(Expr.Call node) {
        Expr.Closure code = null;
        if( node.trailing() != null && node.args().isEmpty() )
            code = node.trailing();
        else if( node.trailing() == null && node.args().size() == 1 && node.args().get(0) instanceof Expr.Closure c )
            code = c;
        if( code == null || code.body().stmts().isEmpty() )
            return null;
        return code.body().stmts().get(0) instanceof Stmt.ExprStmt es && es.expr() instanceof Expr.Ident ve
            ? ve
            : null;
    }

    private void visitBinary(Expr.Binary node) {
        if( node.op() == Expr.BinaryOp.BIT_OR ) {
            visitPipeline(node);
            return;
        }
        visitExpr(node.left());
        visitExpr(node.right());
    }

    private void visitPipeline(Expr.Binary node) {
        var lhs = node.left();
        var rhs = node.right();

        // x | f => f(x)
        if( rhs instanceof Expr.Ident ve ) {
            var symbol = resolution.refs().get(ve);
            if( isCallable(symbol) ) {
                var label = ve.name();
                var preds = visitWithPreds(lhs);
                var dn = addNode(label, Node.Type.OPERATOR, uriOf(symbol), preds);
                vc.putSymbol(label, dn);
                return;
            }
        }

        visitExpr(lhs);
        visitExpr(rhs);
    }

    private void visitTernary(Expr cond, Expr then, Expr orElse) {
        var controlPreds = visitWithPreds(cond);
        var controlDn = current.addNode("", Node.Type.CONTROL, null, controlPreds);

        current.pushSubgraph(controlDn);
        var truePreds = visitWithPreds(then);
        var trueSubgraph = current.popSubgraph();
        currentPreds().addAll(truePreds);

        current.pushSubgraph(controlDn);
        var falsePreds = visitWithPreds(orElse);
        var falseSubgraph = current.popSubgraph();
        currentPreds().addAll(falsePreds);

        // hide ternary expression if both subgraphs are empty
        if( trueSubgraph.isVerbose() && falseSubgraph.isVerbose() ) {
            controlDn.verbose = true;
            currentPreds().addAll(controlPreds);
        }
    }

    private void visitProperty(Expr.Property node) {
        if( isEntryParam(node) ) {
            var name = node.name().text();
            if( !current.inputs.containsKey(name) )
                current.inputs.put(name, addNode(name, Node.Type.NAME, null));
            var dn = current.inputs.get(name);
            dn.verbose = false;
            currentPreds().add(dn);
            return;
        }

        if( visitMethodOutput(node) )
            return;

        visitExpr(node.receiver());
    }

    private boolean isEntryParam(Expr.Property node) {
        return inEntry && node.receiver() instanceof Expr.Ident ve && "params".equals(ve.name());
    }

    /**
     * Visit the output of a process or workflow call, e.g. `PROC.out.foo`
     * or `PROC.out`, and return true, or return false for any other
     * property.
     *
     * @param node
     */
    private boolean visitMethodOutput(Expr.Property node) {
        Expr.Ident target = null;
        String propName = null;
        // named output e.g. PROC.out.foo
        if( node.receiver() instanceof Expr.Property pe ) {
            if( pe.receiver() instanceof Expr.Ident ve && "out".equals(pe.name().text()) ) {
                target = ve;
                propName = node.name().text();
            }
        }
        // single output e.g. PROC.out
        else if( node.receiver() instanceof Expr.Ident ve && "out".equals(node.name().text()) ) {
            target = ve;
        }
        if( target == null )
            return false;

        var symbol = resolution.refs().get(target);
        if( !isCallable(symbol) )
            return false;

        var label = target.name();
        if( propName == null || outputNames(symbol).contains(propName) )
            addOperatorPred(label, uriOf(symbol));
        return true;
    }

    /**
     * Get the names of the outputs of a process or workflow.
     *
     * @param symbol
     */
    private static List<String> outputNames(Symbol symbol) {
        var result = new ArrayList<String>();
        var decl = symbol instanceof Symbol.TopLevel tl ? tl.decl() : null;
        if( decl instanceof Decl.Process pn ) {
            if( pn.output() instanceof Section.OutputValue ov && ov.value() instanceof Expr.Ident ve )
                result.add(ve.name());
            else if( pn.output() instanceof Section.OutputNamed on )
                on.outputs().forEach(p -> result.add(p.name().text()));
            else if( pn.output() instanceof Section.OutputLegacy ol )
                ol.outputs().forEach(d -> addEmitName(d, result));
        }
        else if( decl instanceof Decl.Workflow wn ) {
            if( wn.emit() instanceof Section.EmitValue ev && ev.value() instanceof Expr.Ident ve )
                result.add(ve.name());
            else if( wn.emit() instanceof Section.EmitNamed en )
                en.outputs().forEach(p -> result.add(p.name().text()));
        }
        return result;
    }

    private static void addEmitName(Directive output, List<String> result) {
        for( var arg : output.args() ) {
            if( arg instanceof Expr.NamedArg na && "emit".equals(na.name().text()) && na.value() instanceof Expr.Ident ve ) {
                result.add(ve.name());
                return;
            }
        }
    }

    private void addOperatorPred(String label, URI uri) {
        var dn = getSymbol(label);
        if( dn != null )
            currentPreds().add(dn);
        else
            vc.putSymbol(label, addNode(label, Node.Type.OPERATOR, uri));
    }

    private void visitIdent(Expr.Ident node) {
        var dn = getSymbol(node.name());
        if( dn != null )
            currentPreds().add(dn);
    }

    // helpers

    /**
     * Check whether a symbol is a process or workflow, which is a node
     * of the graph when it is called.
     *
     * @param symbol
     */
    private static boolean isCallable(Symbol symbol) {
        if( symbol instanceof Symbol.TopLevel tl )
            return tl.isProcess() || tl.isWorkflow();
        if( symbol instanceof Symbol.PipelinePart pp )
            return pp.isWorkflow();
        return false;
    }

    private static URI uriOf(Symbol symbol) {
        if( symbol instanceof Symbol.TopLevel tl )
            return tl.module().uri();
        if( symbol instanceof Symbol.PipelinePart pp )
            return pp.module().uri();
        return null;
    }

    private Node getSymbol(String name) {
        var preds = vc.getSymbolPreds(name);
        if( preds.isEmpty() )
            return null;
        if( preds.size() > 1 )
            System.err.println("unmerged symbol " + name + " " + preds);
        return preds.iterator().next();
    }

    private Set<Node> currentPreds() {
        return stackPreds.peek();
    }

    private Set<Node> visitWithPreds(Expr node) {
        // traverse an expression and extract predecessor nodes
        stackPreds.push(new HashSet<>());
        visitExpr(node);
        return stackPreds.pop();
    }

    private Set<Node> visitWithPreds(List<Arg> args) {
        stackPreds.push(new HashSet<>());
        visitArgs(args);
        return stackPreds.pop();
    }

    private Set<Node> visitWithPreds(Stmt.ElseBranch node) {
        stackPreds.push(new HashSet<>());
        if( node instanceof Block block )
            visitBlock(block);
        else if( node instanceof Stmt.If stmt )
            visitIfElse(stmt);
        return stackPreds.pop();
    }

    private Node addNode(String label, Node.Type type, URI uri, Set<Node> preds) {
        var dn = current.addNode(label, type, uri, preds);
        currentPreds().add(dn);
        return dn;
    }

    private Node addNode(String label, Node.Type type, URI uri) {
        return addNode(label, type, uri, new HashSet<>());
    }

}
