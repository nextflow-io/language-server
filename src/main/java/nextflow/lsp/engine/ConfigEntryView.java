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
package nextflow.lsp.engine;

import java.net.URI;

import nextflow.config.spec.SpecNode;
import nextflow.lang.ast.ConfigFile;
import nextflow.lang.diag.ErrorCode;
import nextflow.lang.resolve.ConfigModule;
import nextflow.lang.types.Type;
import nextflow.lsp.ast.ConfigView;

/**
 * View of the built config files of a project.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
final class ConfigEntryView extends EntryView implements ConfigView {

    ConfigEntryView(Engine engine, Project project) {
        super(engine, project, FileKind.CONFIG);
    }

    @Override
    public boolean hasIncludeErrors(URI uri) {
        return getDiagnostics(uri).stream().anyMatch(d -> d.code() == ErrorCode.E0500);
    }

    @Override
    public ConfigModule getConfigModule(URI uri) {
        var entry = entry(uri);
        return entry != null ? entry.config : null;
    }

    @Override
    public ConfigFile getConfigFile(URI uri) {
        var config = getConfigModule(uri);
        return config != null ? config.root() : null;
    }

    @Override
    public SpecNode.Scope getSpec(URI uri) {
        var entry = entry(uri);
        return entry != null ? entry.spec : null;
    }

    @Override
    public Type.RecordType getParams(URI uri) {
        var entry = entry(uri);
        return entry != null ? entry.params : null;
    }

}
