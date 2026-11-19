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

import java.util.List;

import nextflow.lang.resolve.ConfigModule;
import nextflow.lang.resolve.Resolution;
import nextflow.lsp.ast.EntryDiagnostic;
import nextflow.lsp.spec.PluginRef;
import nextflow.lsp.spec.PluginSpec;

/**
 * Validate config options against the config spec.
 *
 * Config scopes from third-party plugins are inferred
 * from the `plugins` block, if specified.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
public class ConfigSpecVisitor {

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

    private final ConfigModule config;

    private final Resolution resolution;

    private final PluginLookup plugins;

    public ConfigSpecVisitor(ConfigModule config, Resolution resolution, PluginLookup plugins) {
        this.config = config;
        this.resolution = resolution;
        this.plugins = plugins;
    }

    /**
     * Get the plugins declared by the `plugins` block.
     */
    public List<PluginRef> getPluginRefs() {
        // TODO(nf-lang migration): restored in phase L2
        return List.of();
    }

    /**
     * Check the config file and return its errors and warnings.
     */
    public List<EntryDiagnostic> visit() {
        // TODO(nf-lang migration): restored in phase L2
        return List.of();
    }

}
