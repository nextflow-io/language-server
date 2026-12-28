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
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import nextflow.lsp.ast.ScriptView;
import nextflow.script.ast.ProcessNode;
import nextflow.script.ast.WorkflowNode;
import org.codehaus.groovy.ast.ASTNode;
import org.codehaus.groovy.ast.expr.Expression;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.jsonrpc.CancelChecker;

import static nextflow.lsp.util.LanguageServerUtils.astNodeToLocation;

/**
 * Build the process graph of a workflow across all the scripts that it
 * includes.
 *
 * The dataflow graph of each workflow is copied once for each call to it, and
 * connected to the takes and emits of the call. Then the processes, inputs and
 * outputs are connected through everything in between.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
public class PipelineGraphBuilder {

    private static final String SCOPE_SEP = ":";

    private final ScriptView ast;

    private final CancelChecker cancelChecker;

    /** The dataflow graphs of each script, which is visited only once. */
    private final Map<URI,DataflowVisitor> visitors = new HashMap<>();

    private final Set<URI> scripts = new LinkedHashSet<>();

    private final List<PipelineGraph.Subworkflow> subworkflows = new ArrayList<>();

    private final Map<String,Integer> callCounts = new HashMap<>();

    /** The vertices that are part of the result, in call order. */
    private final List<Vertex> visible = new ArrayList<>();

    /** The workflows being expanded, to detect recursion. */
    private final Deque<WorkflowNode> stack = new ArrayDeque<>();

    public PipelineGraphBuilder(ScriptView ast, CancelChecker cancelChecker) {
        this.ast = ast;
        this.cancelChecker = cancelChecker;
    }

    /**
     * Build the process graph of a workflow. The script that defines it
     * must not have errors.
     *
     * @param workflow
     */
    public PipelineGraph build(WorkflowNode workflow) {
        var isEntry = workflow.isEntry();
        var root = expand(workflow, isEntry ? "" : workflow.getName(), null);

        var inputs = new ArrayList<Vertex>();
        root.inputs.forEach((name, vertex) -> {
            vertex.node = boundaryNode(isEntry ? "params" : "take", "input", name);
            inputs.add(vertex);
        });
        root.outputs.forEach((name, source) -> {
            var vertex = new Vertex();
            vertex.node = boundaryNode(isEntry ? "publish" : "emit", "output", name);
            vertex.preds.add(source);
            visible.add(vertex);
        });
        visible.addAll(0, inputs);

        var edges = new ArrayList<PipelineGraph.Edge>();
        var sources = new HashSet<Vertex>();
        for( var target : visible ) {
            cancelChecker.checkCanceled();
            for( var source : visiblePreds(target) ) {
                edges.add(new PipelineGraph.Edge(source.node.id(), target.node.id()));
                sources.add(source);
            }
        }

        // an input that only affects a condition is not part of the dataflow
        visible.removeIf(vertex -> "input".equals(vertex.node.kind()) && !sources.contains(vertex));

        return new PipelineGraph(
            visible.stream().map(vertex -> vertex.node).toList(),
            edges,
            subworkflows,
            scripts.stream().map(uri -> new PipelineGraph.Script(uri.toString(), ast.hasErrors(uri))).toList());
    }

    private static PipelineGraph.Node boundaryNode(String scope, String kind, String name) {
        // the output of a workflow with a single unnamed emit
        var displayName = "$out".equals(name) ? "out" : name;
        return new PipelineGraph.Node(scope + "." + displayName, kind, displayName, null, null, null, null);
    }

    /**
     * Get the visible vertices that reach a vertex without passing through
     * another visible vertex.
     *
     * @param target
     */
    private static Set<Vertex> visiblePreds(Vertex target) {
        var result = new LinkedHashSet<Vertex>();
        var visited = new HashSet<Vertex>();
        var queue = new ArrayDeque<Vertex>(target.preds);
        while( !queue.isEmpty() ) {
            var vertex = queue.remove();
            if( vertex == target || !visited.add(vertex) )
                continue;
            if( vertex.node != null )
                result.add(vertex);
            else
                queue.addAll(vertex.preds);
        }
        return result;
    }

    /**
     * Add a copy of the dataflow graph of a workflow, and of every workflow
     * that it calls.
     *
     * @param workflow
     * @param scope     the qualified name of the workflow, empty for the entry workflow
     * @param parent    the id of the subworkflow, or null for the requested workflow
     */
    private Expansion expand(WorkflowNode workflow, String scope, String parent) {
        cancelChecker.checkCanceled();
        stack.push(workflow);

        var uri = ast.getURI(workflow);
        scripts.add(uri);
        var graph = dataflowGraph(uri, workflow);
        var conditions = new HashMap<Node,List<Subgraph>>();
        collectConditions(graph.peekSubgraph(), List.of(), conditions);

        var vertices = new HashMap<Node,Vertex>();
        for( var dn : graph.nodes.values() )
            vertices.put(dn, new Vertex());
        for( var dn : graph.nodes.values() ) {
            for( var pred : dn.preds )
                vertices.get(dn).preds.add(vertices.get(pred));
        }

        for( var dn : graph.nodes.values() ) {
            if( dn.call == null )
                continue;
            var name = scope.isEmpty() ? dn.label : scope + SCOPE_SEP + dn.label;
            var count = callCounts.merge(name, 1, Integer::sum);
            var id = count > 1 ? name + "#" + count : name;
            var definition = dn.call.definition();
            var definitionUri = ast.getURI(definition);
            if( definitionUri != null )
                scripts.add(definitionUri);
            var definitionLocation = location(definition, definitionUri);
            var callLocation = location(dn.call.node(), uri);
            var callConditions = conditions.get(dn).stream().map(s -> condition(s, uri)).toList();

            if( definition instanceof WorkflowNode wn && canExpand(wn, definitionUri) ) {
                subworkflows.add(new PipelineGraph.Subworkflow(id, name, parent, definitionLocation, callLocation, callConditions));
                connect(dn, vertices, expand(wn, name, id));
            }
            else {
                var kind = definition instanceof ProcessNode ? "process" : "workflow";
                var vertex = vertices.get(dn);
                vertex.node = new PipelineGraph.Node(id, kind, name, parent, definitionLocation, callLocation, callConditions);
                visible.add(vertex);
            }
        }

        stack.pop();
        return new Expansion(select(graph.inputs, vertices), select(graph.outputs, vertices));
    }

    private Graph dataflowGraph(URI uri, WorkflowNode workflow) {
        var visitor = visitors.computeIfAbsent(uri, (k) -> {
            var result = new DataflowVisitor(ast.getSourceUnit(uri), ast, true, true);
            result.visit();
            return result;
        });
        return visitor.getGraph(workflow.isEntry() ? "<entry>" : workflow.getName());
    }

    private boolean canExpand(WorkflowNode workflow, URI uri) {
        return uri != null && !ast.hasErrors(uri) && !stack.contains(workflow);
    }

    /**
     * Connect the takes and emits of a call to those of the expanded workflow.
     */
    private static void connect(Node dn, Map<Node,Vertex> vertices, Expansion callee) {
        for( var take : dn.call.takes() ) {
            var input = callee.inputs.get(take.label);
            if( input != null )
                input.preds.add(vertices.get(take));
        }
        dn.call.emits().forEach((name, emit) -> {
            var preds = vertices.get(emit).preds;
            preds.clear();
            var output = callee.outputs.get(name);
            if( output != null )
                preds.add(output);
        });
        // the call itself stands for all outputs, e.g. `FOO.out`
        var preds = vertices.get(dn).preds;
        preds.clear();
        preds.addAll(callee.outputs.values());
    }

    private static Map<String,Vertex> select(Map<String,Node> nodes, Map<Node,Vertex> vertices) {
        var result = new LinkedHashMap<String,Vertex>();
        nodes.forEach((name, dn) -> {
            // an output is null if its value could not be resolved
            if( dn != null )
                result.put(name, vertices.get(dn));
        });
        return result;
    }

    /**
     * Collect the branches that contain each node, outermost first.
     */
    private static void collectConditions(Subgraph subgraph, List<Subgraph> branches, Map<Node,List<Subgraph>> result) {
        for( var dn : subgraph.nodes )
            result.put(dn, branches);
        for( var child : subgraph.subgraphs ) {
            var childBranches = new ArrayList<>(branches);
            childBranches.add(child);
            collectConditions(child, childBranches, result);
        }
    }

    private PipelineGraph.Condition condition(Subgraph branch, URI uri) {
        return new PipelineGraph.Condition(conditionText(branch.condition), branch.negated, location(branch.condition, uri));
    }

    private String conditionText(Expression condition) {
        var source = ast.getSourceText(condition, false, -1);
        if( source == null )
            return "";
        var text = source.strip();
        // the condition of an if statement includes its parentheses
        return isEnclosed(text) ? text.substring(1, text.length() - 1).strip() : text;
    }

    /**
     * Whether the first parenthesis of an expression is closed by the last
     * one, unlike `(a) && (b)`.
     */
    private static boolean isEnclosed(String text) {
        if( !text.startsWith("(") || !text.endsWith(")") )
            return false;
        int depth = 0;
        for( int i = 0; i < text.length() - 1; i++ ) {
            if( text.charAt(i) == '(' )
                depth++;
            else if( text.charAt(i) == ')' )
                depth--;
            if( depth == 0 )
                return false;
        }
        return true;
    }

    private static Location location(ASTNode node, URI uri) {
        return uri != null ? astNodeToLocation(node, uri) : null;
    }

    /**
     * A copy of a dataflow node for one call of its workflow.
     */
    private static class Vertex {

        final Set<Vertex> preds = new LinkedHashSet<>();

        /** The node in the result, or null if the vertex is only passed through. */
        PipelineGraph.Node node;
    }

    private static record Expansion(Map<String,Vertex> inputs, Map<String,Vertex> outputs) {}

}
