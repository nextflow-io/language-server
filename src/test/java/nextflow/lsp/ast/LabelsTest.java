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
package nextflow.lsp.ast;

import java.nio.file.Path;
import java.util.List;

import nextflow.lang.analysis.ScriptAnalysis;
import nextflow.lang.ast.Decl;
import nextflow.lang.resolve.Module;
import nextflow.lang.types.Stdlib;
import nextflow.script.dsl.ProcessDsl;
import nextflow.script.dsl.ScriptDsl;
import nextflow.script.namespaces.ChannelNamespace;
import nextflow.script.types.Channel;
import nextflow.script.types.shim.Iterable;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Specifies the labels and documentation of definitions.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
class LabelsTest {

    static final Stdlib STDLIB = Stdlib.standard();

    /**
     * A declaration of a script, with the results of its analysis.
     */
    record Declared(Definition definition, Labels.Context context) {

        String label() {
            return Labels.label(definition, context);
        }

        String documentation() {
            return Labels.documentation(definition, context);
        }
    }

    /**
     * Analyse a script and get its first declaration of a given type.
     */
    static Declared declaration(String text, Class<? extends Decl> type) {
        var module = Module.parse(Path.of(System.getProperty("java.io.tmpdir"), "main.nf"), text);
        var analysis = new ScriptAnalysis(STDLIB, (path) -> null, module.path().getParent());
        analysis.add(List.of(module));
        analysis.analyze();
        var decl = module.root().decls().stream().filter(type::isInstance).findFirst().orElseThrow();
        var definition = new Definition.Source(module.uri(), decl, Definitions.nameOf(decl));
        return new Declared(definition, Labels.Context.of(analysis, module));
    }

    static Definition.Method method(Class<?> owner, String name) {
        return new Definition.Method(STDLIB.decl(owner).findMethods(name).get(0));
    }

    /**
     * Assert that a description from an upstream annotation is
     * present, trimmed and unindented, without pinning its text.
     */
    static void assertDescription(String docs) {
        assertThat(docs).isNotBlank().isEqualTo(docs.strip());
        assertThat(docs.lines()).noneMatch(line -> line.startsWith(" "));
    }

    @Test
    void getLabelAndDocsForClass() {
        var type = new Definition.Type(STDLIB.decl(Channel.class));

        assertThat(Labels.label(type, null)).isEqualTo("type Channel");

        var enumType = declaration("""
            /**
             * Enumeration of sequence types.
             */
            enum SequenceTypes {
                DNA
            }
            """, Decl.EnumType.class);

        assertThat(enumType.label()).isEqualTo("enum SequenceTypes");
        assertThat(enumType.documentation()).isEqualTo("Enumeration of sequence types.");
    }

    @Test
    void getLabelAndDocsForFeatureFlag() {
        var flag = new Definition.FeatureFlag("nextflow.enable.strict", STDLIB.featureFlags().get("nextflow.enable.strict"));

        assertThat(Labels.label(flag, null)).isEqualTo("(feature flag) nextflow.enable.strict");
        assertDescription(Labels.documentation(flag, null));
    }

    @Test
    void getLabelAndDocsForWorkflow() {
        var entry = declaration("""
            workflow {
            }
            """, Decl.UnnamedWorkflow.class);

        assertThat(entry.label()).isEqualTo("workflow <entry>");

        var workflow = declaration("""
            /**
             * Run the FOO workflow.
             */
            workflow FOO {
            }
            """, Decl.Workflow.class);

        assertThat(workflow.label()).isEqualTo("""
            workflow FOO {
              take:
              <none>

              emit:
              <none>
            }""");
        assertThat(workflow.documentation()).isEqualTo("Run the FOO workflow.");
    }

    @Test
    void getLabelAndDocsForProcess() {
        var process = declaration("""
            /**
             * Run the BAR process.
             */
            process BAR {
                script:
                'script'
            }
            """, Decl.Process.class);

        assertThat(process.label()).isEqualTo("""
            process BAR {
              input:
              <none>

              output:
              <none>
            }""");
        assertThat(process.documentation()).isEqualTo("Run the BAR process.");
    }

    @Test
    void getLabelAndDocsForFunction() {
        var function = declaration("""
            /**
             * Say hello to someone.
             */
            def sayHello(message, target) {
            }
            """, Decl.Function.class);

        assertThat(function.label()).isEqualTo("def sayHello(message, target)");
        assertThat(function.documentation()).isEqualTo("Say hello to someone.");
    }

    @Test
    void getLabelAndDocsForBuiltinFunction() {
        var definition = method(ScriptDsl.class, "env");

        assertThat(Labels.label(definition, null)).isEqualTo("env(name: String) -> String");
        assertDescription(Labels.documentation(definition, null));
    }

    @Test
    void getLabelAndDocsForNamespaceFunction() {
        var definition = method(ChannelNamespace.class, "of");

        assertThat(Labels.label(definition, null)).isEqualTo("of(values...: E) -> Channel<E>");
        assertDescription(Labels.documentation(definition, null));
    }

    @Test
    void getLabelAndDocsForMethod() {
        var definition = method(Iterable.class, "collect");

        assertThat(Labels.label(definition, null)).isEqualTo("Iterable collect(transform: (E) -> R) -> Iterable<R>");
        assertDescription(Labels.documentation(definition, null));
    }

    @Test
    void getLabelAndDocsForProcessDirective() {
        var definition = method(ProcessDsl.DirectiveDsl.class, "executor");

        assertThat(Labels.label(definition, null)).isEqualTo("executor(value: String)");
        assertDescription(Labels.documentation(definition, null));
    }

}
