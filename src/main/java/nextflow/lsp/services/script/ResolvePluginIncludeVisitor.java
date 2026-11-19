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

import java.util.List;

import nextflow.lang.resolve.Module;
import nextflow.lsp.ast.EntryDiagnostic;
import nextflow.lsp.spec.PluginSpec;

/**
 * Resolve plugin includes against plugin specs.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
public class ResolvePluginIncludeVisitor {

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
     * Check the plugin includes of the script and return the errors.
     */
    public List<EntryDiagnostic> visit() {
        // TODO(nf-lang migration): restored in phase L2
        return List.of();
    }

}
