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
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import nextflow.lang.analysis.ScriptAnalysis;
import nextflow.lang.ast.Decl;
import nextflow.lang.ast.ScriptFile;
import nextflow.lang.resolve.Module;
import nextflow.lang.types.Typing;
import nextflow.lsp.ast.Located;
import nextflow.lsp.ast.ScriptView;
import nextflow.lsp.spec.ParameterSchema;

/**
 * View of the built scripts of a project.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
final class ScriptEntryView extends EntryView implements ScriptView {

    ScriptEntryView(Engine engine, Project project) {
        super(engine, project, FileKind.SCRIPT);
    }

    @Override
    public Path getProjectDir() {
        engine.checkEngineThread();
        return project.root;
    }

    @Override
    public Module getModule(URI uri) {
        var entry = entry(uri);
        return entry != null ? entry.module : null;
    }

    @Override
    public ScriptFile getScriptFile(URI uri) {
        var module = getModule(uri);
        return module != null ? module.root() : null;
    }

    @Override
    public Typing getTyping(URI uri) {
        var entry = entry(uri);
        return entry != null ? entry.typing : null;
    }

    @Override
    public ScriptAnalysis getAnalysis(URI uri) {
        var entry = entry(uri);
        return entry != null ? entry.analysis : null;
    }

    @Override
    public ParameterSchema getParameterSchema(URI uri) {
        var entry = entry(uri);
        return entry != null ? entry.schema : null;
    }

    @Override
    public List<Decl.Include> getIncludes(URI uri) {
        return getDeclarations(uri, Decl.Include.class);
    }

    @Override
    public <T extends Decl> List<Located<T>> getDeclarations(Class<T> type) {
        var result = new ArrayList<Located<T>>();
        for( var uri : getUris() ) {
            for( var decl : getDeclarations(uri, type) )
                result.add(new Located<>(uri, decl));
        }
        return result;
    }

    @Override
    public <T extends Decl> List<T> getDeclarations(URI uri, Class<T> type) {
        var root = getScriptFile(uri);
        if( root == null )
            return List.of();
        var result = new ArrayList<T>();
        for( var decl : root.decls() ) {
            if( type.isInstance(decl) )
                result.add(type.cast(decl));
        }
        return result;
    }

}
