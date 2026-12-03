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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import nextflow.config.spec.SpecNode;
import nextflow.lang.ast.ConfigStmt;
import nextflow.lang.ast.Expr;
import nextflow.lang.ast.Name;
import nextflow.lang.diag.Severity;
import nextflow.lang.resolve.ConfigModule;
import nextflow.lang.resolve.Resolution;
import nextflow.lang.source.Span;
import nextflow.lang.types.Assignability;
import nextflow.lang.types.ConfigTypes;
import nextflow.lang.types.Stdlib;
import nextflow.lang.types.Type;
import nextflow.lsp.ast.EntryDiagnostic;
import nextflow.lsp.spec.ConfigSpecFactory;
import nextflow.lsp.spec.PluginRef;
import nextflow.lsp.spec.PluginSpec;

/**
 * Validate config options against the config spec.
 *
 * Config scopes from third-party plugins are inferred
 * from the `plugins` block, if specified.
 *
 * Engine-confined: the types of setting values are inferred
 * lazily, in file order, so that a `params` reference is typed
 * by the params assigned above it.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
public class ConfigSpecVisitor {

    /**
     * Source of plugin specs for the plugins declared by a config file.
     */
    public interface PluginLookup {

        /**
         * Get the spec of a plugin release, or null if it is not
         * available (unknown, or still being fetched).
         *
         * @param ref
         */
        PluginSpec get(PluginRef ref);

        /**
         * Whether the spec of a plugin release is not known yet,
         * because it is still being fetched.
         *
         * @param ref
         */
        boolean isPending(PluginRef ref);
    }

    private static final Stdlib STDLIB = Stdlib.standard();

    private final ConfigModule config;

    private final PluginLookup plugins;

    private final ConfigTypes types;

    private final List<String> scopes = new ArrayList<>();

    private final List<EntryDiagnostic> diagnostics = new ArrayList<>();

    private SpecNode.Scope spec;

    // the plugins declared by the config file
    private List<PluginRef> pluginRefs = List.of();

    // whether the config scopes of some declared plugins are not known yet
    private boolean pendingScopes;

    // the params assigned so far, with the unknown type if dynamic
    private final Map<String,Type> params = new LinkedHashMap<>();

    public ConfigSpecVisitor(ConfigModule config, Resolution resolution, PluginLookup plugins) {
        this.config = config;
        this.plugins = plugins;
        // a params reference is typed by the params assigned before it
        this.types = new ConfigTypes(STDLIB, config, resolution, (ident) -> new Type.RecordType(new LinkedHashMap<>(params)));
    }

    /**
     * Get the plugins declared by the `plugins` block, after {@link #visit}.
     */
    public List<PluginRef> getPluginRefs() {
        return pluginRefs;
    }

    /**
     * Get the config spec of the file, with the config scopes of its
     * plugins, after {@link #visit}.
     */
    public SpecNode.Scope getSpec() {
        return spec;
    }

    /**
     * Get the params assigned by the file, after {@link #visit}.
     */
    public Type.RecordType getParams() {
        return new Type.RecordType(new LinkedHashMap<>(params));
    }

    /**
     * Check the config file and return its errors and warnings.
     */
    public List<EntryDiagnostic> visit() {
        var root = config.root();
        spec = specWithPluginScopes(root.stmts());
        visitStmts(root.stmts());
        return diagnostics;
    }

    private SpecNode.Scope specWithPluginScopes(List<ConfigStmt> stmts) {
        var children = new HashMap<String,SpecNode>();
        children.putAll(ConfigSpecFactory.defaultScopes());
        children.putAll(pluginConfigScopes(stmts));
        return new SpecNode.Scope("", children);
    }

    private Map<String,SpecNode> pluginConfigScopes(List<ConfigStmt> stmts) {
        // get plugin refs from `plugins` block
        var refs = new ArrayList<PluginRef>();
        for( var stmt : stmts ) {
            if( !(stmt instanceof ConfigStmt.Plugins block) || !"plugins".equals(block.name().text()) )
                continue;
            for( var directive : block.body() ) {
                if( directive.args().isEmpty() || !(directive.args().get(0) instanceof Expr.StrLit lit) || lit.value() == null )
                    continue;
                var tokens = lit.value().split("@");
                var name = tokens[0];
                var version = tokens.length == 2 ? tokens[1] : null;
                refs.add(new PluginRef(name, version));
            }
        }

        // collect config scopes from plugin specs
        var result = new HashMap<String,SpecNode>();
        for( var ref : refs ) {
            var spec = plugins.get(ref);
            if( spec != null )
                result.putAll(spec.configScopes());
        }
        pendingScopes = refs.stream().anyMatch(plugins::isPending);
        pluginRefs = List.copyOf(refs);
        return result;
    }

    private void visitStmts(List<ConfigStmt> stmts) {
        for( var stmt : stmts ) {
            // TODO(java21): pattern switch
            if( stmt instanceof ConfigStmt.Assign assign )
                visitAssign(assign);
            else if( stmt instanceof ConfigStmt.Scope scope )
                visitScope(scope);
            else if( stmt instanceof ConfigStmt.Selector selector )
                // exclude selector name from scope stack
                visitStmts(selector.body());
        }
    }

    private void visitScope(ConfigStmt.Scope node) {
        if( node.name().isMissing() )
            return;
        // exclude profiles.<profile> from scope stack
        if( scopes.size() == 1 && "profiles".equals(scopes.get(0)) ) {
            scopes.clear();
            visitStmts(node.body());
            scopes.add("profiles");
            return;
        }
        scopes.add(node.name().text());
        visitStmts(node.body());
        scopes.remove(scopes.size() - 1);
    }

    private void visitAssign(ConfigStmt.Assign node) {
        if( node.path().isEmpty() || node.path().stream().anyMatch(Name::isMissing) )
            return;
        var names = new ArrayList<>(scopes);
        for( var name : node.path() )
            names.add(name.text());

        // validate dynamic scopes (env, params, etc)
        var scope = names.get(0);
        if( "env".equals(scope) ) {
            var envName = String.join(".", names.subList(1, names.size()));
            if( envName.contains(".") )
                diagnostics.add(EntryDiagnostic.of(Severity.ERROR, "Invalid environment variable name '" + envName + "'", node.span()));
            return;
        }
        if( "params".equals(scope) ) {
            declareParam(names, node.value());
            return;
        }

        // validate config option
        var fqName = String.join(".", names);
        if( fqName.startsWith("process.ext.") )
            return;
        var option = spec.getOption(names);
        if( option == null ) {
            // the scope may be defined by a plugin whose spec is not known yet
            if( pendingScopes && !ConfigSpecFactory.defaultScopes().containsKey(scope) )
                return;
            warn("Unrecognized config option '" + fqName + "'", node);
            return;
        }
        // validate type
        var actualType = inferredType(node.value(), names);
        if( isAnyAssignableFrom(option.types(), actualType) )
            return;
        var validTypes = option.types().stream()
            .map(Stdlib::displayName)
            .distinct()
            .sorted()
            .collect(Collectors.joining(", "));
        var actualName = Assignability.getName(actualType);
        var message = option.types().size() == 1
            ? "Config option '" + fqName + "' with type " + Stdlib.displayName(option.types().get(0)) + " cannot be assigned to value with type " + actualName
            : "Config option '" + fqName + "' cannot be assigned to value with type " + actualName + " -- valid types are: " + validTypes;
        warn(message, node);
    }

    /**
     * Declare a param from a config assignment. A param assigned at a nested
     * name (`params.foo.bar`) or assigned twice with different types is
     * declared as dynamic so that references to it are not type-checked.
     */
    private void declareParam(List<String> names, Expr value) {
        if( names.size() < 2 )
            return;
        var name = names.get(1);
        var type = names.size() == 2
            ? inferredType(value, names)
            : Type.UNKNOWN;
        var existing = params.get(name);
        if( existing != null ) {
            if( !Assignability.isEqual(existing, type) )
                params.put(name, Type.UNKNOWN);
            return;
        }
        params.put(name, type);
    }

    /**
     * Get the type of a setting value. A closure in the `process`
     * scope is a dynamic setting, whose type is its return type.
     */
    private Type inferredType(Expr value, List<String> names) {
        if( value == null )
            return Type.UNKNOWN;
        if( value instanceof Expr.Closure closure && "process".equals(names.get(0)) )
            return types.returnType(closure);
        return types.typeOf(value);
    }

    private static boolean isAnyAssignableFrom(List<java.lang.reflect.Type> targetTypes, Type sourceType) {
        if( targetTypes.isEmpty() || Assignability.isObject(sourceType) )
            return true;
        for( var t : targetTypes ) {
            var targetType = STDLIB.typeOf(t);
            // a closure option accepts a closure with declared params
            if( targetType instanceof Type.FunctionType target && target.anyParams() && sourceType instanceof Type.FunctionType )
                return true;
            if( Assignability.isAssignableFrom(targetType, sourceType, false) )
                return true;
        }
        return false;
    }

    private void warn(String message, ConfigStmt.Assign node) {
        var path = node.path();
        var span = Span.cover(path.get(0).span(), path.get(path.size() - 1).span());
        diagnostics.add(EntryDiagnostic.of(Severity.WARNING, message, span));
    }

}
