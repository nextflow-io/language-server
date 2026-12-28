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
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Stack;

import org.codehaus.groovy.ast.ASTNode;
import org.codehaus.groovy.ast.MethodNode;
import org.codehaus.groovy.ast.expr.Expression;

/**
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 * @author Erik Danielsson <danielsson.erik.0@gmail.com>
 */
class Graph {

    public final Map<String,Node> inputs = new HashMap<>();

    public final Map<Integer,Node> nodes = new HashMap<>();

    public final Map<String,Node> outputs = new HashMap<>();

    private Stack<Subgraph> subgraphs = new Stack<>();

    private int nextSubgraphId = 0;

    public Graph() {
        pushSubgraph();
    }

    public Subgraph peekSubgraph() {
        return subgraphs.peek();
    }

    public void pushSubgraph() {
        subgraphs.push(new Subgraph(nextSubgraphId, null, null, false));
        nextSubgraphId += 1;
    }

    /**
     * Enter a branch of a conditional.
     *
     * @param dn
     * @param condition
     * @param negated   whether it is the else (or false) branch
     */
    public void pushSubgraph(Node dn, Expression condition, boolean negated) {
        subgraphs.push(new Subgraph(nextSubgraphId, dn, condition, negated));
        nextSubgraphId += 1;
    }

    public Subgraph popSubgraph() {
        var result = subgraphs.pop();
        subgraphs.peek().subgraphs.add(result);
        return result;
    }

    public Node addNode(String label, Node.Type type, URI uri, Set<Node> preds) {
        var id = nodes.size();
        var dn = new Node(id, label, type, uri, preds);
        nodes.put(id, dn);
        subgraphs.peek().nodes.add(dn);
        return dn;
    }
}


class Subgraph {

    public final int id;

    public final Node pred;

    /** The condition of the branch, or null for the root subgraph. */
    public final Expression condition;

    /** Whether the branch is taken when the condition is false. */
    public final boolean negated;

    public final List<Subgraph> subgraphs = new ArrayList<>();

    public final Set<Node> nodes = new HashSet<>();

    public Subgraph(int id, Node pred, Expression condition, boolean negated) {
        this.id = id;
        this.pred = pred;
        this.condition = condition;
        this.negated = negated;
    }

    public boolean isVerbose() {
        return nodes.stream().allMatch(n -> n.verbose);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof Subgraph s && this.id == s.id;
    }

    @Override
    public int hashCode() {
        return id;
    }
}


class Node {
    public enum Type {
        NAME,
        OPERATOR,
        CONTROL
    }

    public final int id;
    public final String label;
    public final Type type;
    public final URI uri;
    public final Set<Node> preds;

    public boolean verbose;

    /** The process or workflow call that this node stands for, or null. */
    public Call call;

    public Node(int id, String label, Type type, URI uri, Set<Node> preds) {
        this.id = id;
        this.label = label;
        this.type = type;
        this.uri = uri;
        this.preds = preds;
        this.verbose = (type == Type.NAME);
    }

    public void addPredecessors(Set<Node> preds) {
        this.preds.addAll(preds);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof Node n && this.id == n.id;
    }

    @Override
    public int hashCode() {
        return id;
    }

    @Override
    public String toString() {
        var predIds = preds.stream().map(p -> p.id).toList();
        return String.format("id=%s,label='%s',type=%s,preds=%s", id, label, type, predIds);
    }
}


/**
 * A process or workflow call.
 *
 * @param node          the call, or the name of the callee in a pipeline (`x | FOO`)
 * @param definition
 * @param takes         the node of each argument of an expanded workflow call
 * @param emits         the node of each output of an expanded workflow call, by name
 */
record Call(
    ASTNode node,
    MethodNode definition,
    List<Node> takes,
    Map<String,Node> emits
) {}
