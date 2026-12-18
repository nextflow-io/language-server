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

import java.util.ArrayList;
import java.util.List;

import nextflow.lang.ast.Decl;
import nextflow.lang.diag.Severity;
import nextflow.lang.resolve.Module;
import nextflow.lang.types.MethodDecl;
import nextflow.lsp.ast.EntryDiagnostic;
import nextflow.lsp.spec.PluginSpec;

/**
 * Check plugin includes against plugin specs.
 *
 * The functions of a plugin are given to the nf-lang analysis
 * separately (see {@link #functions}), so that typed scripts
 * check their calls.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
public class ResolvePluginIncludeVisitor {

    public static final String PLUGIN_PREFIX = "plugin/";

    /**
     * Source of plugin specs for the plugin includes of a script.
     */
    public interface PluginResolver {

        /**
         * Get the spec of the plugin with the given name, as declared
         * by the governing config file, or null if it is not available.
         *
         * @param name
         */
        PluginSpec get(String name);

        /**
         * Whether the spec of the given plugin is still being fetched,
         * in which case a missing spec is not reported.
         *
         * @param name
         */
        boolean isPending(String name);
    }

    private final Module module;

    private final PluginResolver plugins;

    public ResolvePluginIncludeVisitor(Module module, PluginResolver plugins) {
        this.module = module;
        this.plugins = plugins;
    }

    /**
     * Get the plugin name of an include source, or null if it is not
     * a plugin include.
     *
     * @param source
     */
    public static String pluginName(String source) {
        if( source == null || !source.startsWith(PLUGIN_PREFIX) )
            return null;
        var name = source.substring(PLUGIN_PREFIX.length());
        var slash = name.indexOf('/');
        return slash != -1 ? name.substring(0, slash) : name;
    }

    /**
     * Get the overloads of a function of a plugin, as a plugin include
     * resolves to. Factories and operators are not resolved.
     *
     * @param spec
     * @param name
     */
    public static List<MethodDecl> functions(PluginSpec spec, String name) {
        return findMethods(spec.functions(), name);
    }

    /**
     * Check the plugin includes of the script and return the problems,
     * as warnings, since they depend on the plugin registry.
     */
    public List<EntryDiagnostic> visit() {
        var result = new ArrayList<EntryDiagnostic>();
        for( var decl : module.root().decls() ) {
            if( !(decl instanceof Decl.Include node) || node.source() == null )
                continue;
            var pluginName = pluginName(node.source().value());
            if( pluginName == null )
                continue;
            var spec = plugins.get(pluginName);
            if( spec == null ) {
                if( plugins.isPending(pluginName) )
                    continue;
                result.add(EntryDiagnostic.of(Severity.WARNING, "Plugin '" + pluginName + "' does not exist or is not specified in the configuration file", node.span()));
                continue;
            }
            for( var entry : node.names() ) {
                var entryName = entry.name().text();
                if( entry.name().isMissing() )
                    continue;
                if( !findMethods(spec.functions(), entryName).isEmpty() )
                    continue;
                if( !findMethods(spec.factories(), entryName).isEmpty() )
                    continue;
                if( !findMethods(spec.operators(), entryName).isEmpty() )
                    continue;
                result.add(EntryDiagnostic.of(Severity.WARNING, "Included name '" + entryName + "' is not defined in plugin '" + pluginName + "'", node.span()));
            }
        }
        return result;
    }

    private static List<MethodDecl> findMethods(List<MethodDecl> methods, String name) {
        return methods.stream()
            .filter(mn -> mn.name().equals(name))
            .toList();
    }

}
