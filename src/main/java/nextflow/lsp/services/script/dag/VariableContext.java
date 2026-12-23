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

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.Stack;

/**
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 * @author Erik Danielsson <danielsson.erik.0@gmail.com>
 */
class VariableContext {

    private Stack<Map<String,Variable>> scopes = new Stack<>();

    public VariableContext() {
        scopes.push(new HashMap<>());
    }

    /**
     * Enter a new scope, inheriting all symbols defined
     * in the parent scope.
     */
    public void pushScope() {
        var newScope = new HashMap<String,Variable>();
        scopes.push(newScope);
    }

    /**
     * Exit the current scope.
     */
    public Map<String,Variable> popScope() {
        return scopes.pop();
    }

    /**
     * Get the active instance of a given symbol, i.e. from
     * the innermost scope that assigns it.
     *
     * @param name
     */
    public Variable getSymbol(String name) {
        for( int i = scopes.size() - 1; i >= 0; i-- ) {
            var scope = scopes.get(i);
            if( scope.containsKey(name) )
                return scope.get(name);
        }
        return null;
    }

    /**
     * Get the current predecessors of a given symbol.
     *
     * @param name
     */
    public Set<Node> getSymbolPreds(String name) {
        var variable = getSymbol(name);
        return variable != null
            ? variable.preds
            : Collections.emptySet();
    }

    /**
     * Put a symbol into the current scope.
     *
     * @param name
     * @param dn
     * @param isLocal
     */
    public void putSymbol(String name, Node dn, boolean isLocal) {
        var variable = getSymbol(name);
        var depth = variable != null
            ? variable.depth
            : isLocal ? currentDepth() : 1;
        var preds = Set.of(dn);
        scopes.peek().put(name, new Variable(depth, preds));
    }

    public void putSymbol(String name, Node dn) {
        putSymbol(name, dn, false);
    }

    /**
     * Merge two conditional scopes into the current scope.
     *
     * A symbol that is assigned in only one branch keeps its value from
     * before the conditional (if any) in the other branch, so both values
     * are propagated.
     *
     * @param ifScope
     * @param elseScope
     */
    public Set<String> mergeConditionalScopes(Map<String,Variable> ifScope, Map<String,Variable> elseScope) {
        var names = new HashSet<String>(ifScope.keySet());
        names.addAll(elseScope.keySet());

        var allSymbols = new HashMap<String,Variable>();

        for( var name : names ) {
            var before = getSymbol(name);
            var ifVariable = ifScope.getOrDefault(name, before);
            var elseVariable = elseScope.getOrDefault(name, before);
            var variable = ifVariable == null ? elseVariable
                : elseVariable == null ? ifVariable
                : ifVariable.union(elseVariable);

            // skip symbols that are local to a branch
            if( variable.depth > currentDepth() )
                continue;

            allSymbols.put(name, variable);
        }

        // add merged symbols to current scope
        scopes.peek().putAll(allSymbols);

        // return the set of merged symbols
        return allSymbols.keySet();
    }

    private int currentDepth() {
        return scopes.size();
    }

}


class Variable {

    public final int depth;

    public final Set<Node> preds;

    Variable(int depth, Set<Node> preds) {
        this.depth = depth;
        this.preds = preds;
    }

    public Variable union(Variable other) {
        var allPreds = new HashSet<Node>(preds);
        allPreds.addAll(other.preds);
        return new Variable(depth, allPreds);
    }
}
