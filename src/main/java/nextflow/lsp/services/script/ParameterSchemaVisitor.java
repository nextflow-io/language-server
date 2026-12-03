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
import nextflow.lang.ast.Expr;
import nextflow.lang.ast.Nodes;
import nextflow.lang.diag.Severity;
import nextflow.lang.resolve.Module;
import nextflow.lang.resolve.Resolution;
import nextflow.lang.resolve.Symbol;
import nextflow.lsp.ast.EntryDiagnostic;
import nextflow.lsp.spec.ParameterSchema;

/**
 * Validate params based on the JSON schema.
 *
 * The schema applies to the entry workflow of a script without a
 * params block. Its params are also declared to the nf-lang
 * analysis (`ScriptAnalysis.declareParams`), so that typed scripts
 * check their types.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
public class ParameterSchemaVisitor {

    private final Module module;

    private final Resolution resolution;

    private final ParameterSchema schema;

    /**
     * @param module
     * @param resolution
     * @param schema the parameter schema next to the script, or null
     */
    public ParameterSchemaVisitor(Module module, Resolution resolution, ParameterSchema schema) {
        this.module = module;
        this.resolution = resolution;
        this.schema = schema;
    }

    /**
     * Get the entry workflow of a script to which a parameter schema
     * applies, or null if it has none or if it has a params block.
     *
     * @param module
     */
    public static Decl entryWorkflow(Module module) {
        Decl entry = null;
        Decl.Snippet snippet = null;
        var hasDeclarations = false;
        for( var decl : module.root().decls() ) {
            if( decl instanceof Decl.Params )
                return null;
            if( decl instanceof Decl.UnnamedWorkflow )
                entry = decl;
            if( decl instanceof Decl.Snippet s )
                snippet = s;
            else if( !(decl instanceof Decl.Error) )
                hasDeclarations = true;
        }
        if( entry == null && snippet != null && !hasDeclarations )
            entry = snippet;
        return entry;
    }

    /**
     * Check the params of the entry workflow and return the errors.
     */
    public List<EntryDiagnostic> visit() {
        if( schema == null )
            return List.of();
        var entry = entryWorkflow(module);
        if( entry == null )
            return List.of();
        if( schema.isInvalid() )
            return List.of(EntryDiagnostic.of(Severity.ERROR, "Failed to parse parameter schema -- check nextflow_schema.json for possible errors", entry.span()));
        if( schema.params().isEmpty() )
            return List.of();
        var result = new ArrayList<EntryDiagnostic>();
        Nodes.walk(entry, (node) -> {
            if( node instanceof Expr.Property p && isParams(p.receiver()) && !p.name().isMissing() ) {
                var property = p.name().text();
                if( !schema.params().containsKey(property) )
                    result.add(EntryDiagnostic.of(Severity.ERROR, "Unrecognized parameter `" + property + "`", p.span()));
            }
            return true;
        });
        return result;
    }

    private boolean isParams(Expr receiver) {
        return receiver instanceof Expr.Ident ident
            && "params".equals(ident.name())
            && !(resolution.refs().get(ident) instanceof Symbol.Local);
    }

}
