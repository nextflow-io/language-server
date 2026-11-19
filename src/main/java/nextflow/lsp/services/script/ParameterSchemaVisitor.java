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
import nextflow.lang.resolve.Resolution;
import nextflow.lsp.ast.EntryDiagnostic;

/**
 * Validate params based on the JSON schema.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
public class ParameterSchemaVisitor {

    private final Module module;

    private final Resolution resolution;

    public ParameterSchemaVisitor(Module module, Resolution resolution) {
        this.module = module;
        this.resolution = resolution;
    }

    /**
     * Check the params of the entry workflow and return the errors.
     */
    public List<EntryDiagnostic> visit() {
        // TODO(nf-lang migration): restored in phase L2
        return List.of();
    }

}
