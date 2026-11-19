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
import java.util.Map;

import nextflow.lsp.ast.ConfigView;
import nextflow.lsp.ast.ScriptView;
import org.eclipse.lsp4j.jsonrpc.CancelChecker;

/**
 * Resolve the config settings that apply to a process, as a cascade of
 * layers ordered by precedence, with the winning layer for each directive
 * marked as active.
 *
 * The cascade is static -- values are rendered as source text rather than
 * evaluated, since the language server has no config evaluator.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
public class ConfigPreviewProvider {

    private ScriptView scriptAst;

    private ConfigView configAst;

    private CancelChecker cancelChecker;

    public ConfigPreviewProvider(ScriptView scriptAst, ConfigView configAst, CancelChecker cancelChecker) {
        this.scriptAst = scriptAst;
        this.configAst = configAst;
        this.cancelChecker = cancelChecker;
    }

    /**
     * Preview the config settings that apply to a process.
     *
     * @param documentUri
     * @param processName
     * @param profiles
     *      The config profiles to apply, in order of increasing precedence.
     * @param qualifiedName
     *      The name of the invocation to preview, including the scope of the
     *      enclosing workflows, or null to preview the process on its own.
     */
    public Map<String,Object> previewConfig(String documentUri, String processName, List<String> profiles, String qualifiedName) {
        // TODO(nf-lang migration): restored in phase L5
        return Map.of();
    }

}
