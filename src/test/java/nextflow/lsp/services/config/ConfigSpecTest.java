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

import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;

import nextflow.lang.diag.Severity;
import nextflow.lang.resolve.ConfigModule;
import nextflow.lang.resolve.ConfigResolver;
import nextflow.lang.resolve.SourceLoader;
import nextflow.lang.source.SourceFile;
import nextflow.lang.types.Stdlib;
import nextflow.lsp.ast.EntryDiagnostic;
import nextflow.lsp.spec.PluginRef;
import nextflow.lsp.spec.PluginSpec;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Specifies the validation of config settings against the config spec.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
class ConfigSpecTest {

    static final ConfigSpecVisitor.PluginLookup NO_PLUGINS = new ConfigSpecVisitor.PluginLookup() {
        @Override
        public PluginSpec get(PluginRef ref) {
            return null;
        }

        @Override
        public boolean isPending(PluginRef ref) {
            return false;
        }
    };

    static final SourceLoader NO_SOURCES = (path) -> null;

    /**
     * A diagnostic with the 1-based line and column of its start.
     */
    record Message(int line, int column, String message) {}

    static List<Message> check(String contents, Severity severity) {
        var config = ConfigModule.parse(Path.of("/project/nextflow.config"), contents);
        var resolution = new ConfigResolver(Stdlib.standard(), NO_SOURCES, config).resolve();
        var source = config.source();
        return new ConfigSpecVisitor(config, resolution, NO_PLUGINS).visit().stream()
            .filter(d -> d.severity() == severity)
            .sorted(Comparator.comparingInt(d -> d.span().start()))
            .map(d -> message(source, d))
            .toList();
    }

    static Message message(SourceFile source, EntryDiagnostic d) {
        var start = d.span().start();
        return new Message(source.line(start), source.column(start), d.message());
    }

    static List<Message> getErrors(String contents) {
        return check(contents, Severity.ERROR);
    }

    static List<Message> getWarnings(String contents) {
        return check(contents, Severity.WARNING);
    }

    @Test
    void reportErrorForInvalidEnvironmentVariableName() {
        var errors = getErrors("""
            env {
                foo.bar = 'HELLO'
            }
            """);
        assertThat(errors).hasSize(1);
        assertThat(errors.get(0).line()).isEqualTo(2);
        assertThat(errors.get(0).column()).isEqualTo(5);
        assertThat(errors.get(0).message()).isEqualTo("Invalid environment variable name 'foo.bar'");

        errors = getErrors("""
            env {
                FOO_BAR = 'HELLO'
            }
            """);
        assertThat(errors).isEmpty();
    }

    @Test
    void doNotReportParamsAsUnrecognized() {
        var warnings = getWarnings("""
            params {
                publish_mode = 'copy'
            }
            """);
        assertThat(warnings).isEmpty();
    }

    @Test
    void inferParamTypesFromParamDeclarations() {
        var warnings = getWarnings("""
            params.cpus = 'two'
            process.cpus = params.cpus
            """);
        assertThat(warnings).hasSize(1);
        assertThat(warnings.get(0).message()).contains("Config option 'process.cpus'");

        warnings = getWarnings("""
            params.cpus = 2
            process.cpus = params.cpus
            """);
        assertThat(warnings).isEmpty();

        warnings = getWarnings("""
            process.cpus = params.cpus
            """);
        assertThat(warnings).isEmpty();
    }

    @Test
    void doNotInferTypeOfParamDeclaredTwiceWithDifferentTypes() {
        var warnings = getWarnings("""
            params.cpus = 2
            profiles {
                big {
                    params.cpus = 'many'
                }
            }
            process.cpus = params.cpus
            """);
        assertThat(warnings).isEmpty();
    }

    @Test
    void doNotCheckProcessExtSettings() {
        var warnings = getWarnings("""
            process {
                ext.prefix = { meta.id }
            }
            """);
        assertThat(warnings).isEmpty();
    }

    @Test
    void reportWarningForUnrecognizedConfigSettings() {
        var warnings = getWarnings("""
            wokDir = 'work'
            workDir = 'work'

            process {
                cpu = 2
                cpus = 2
            }
            """);
        assertThat(warnings).hasSize(2);
        assertThat(warnings.get(0).line()).isEqualTo(1);
        assertThat(warnings.get(0).column()).isEqualTo(1);
        assertThat(warnings.get(0).message()).isEqualTo("Unrecognized config option 'wokDir'");
        assertThat(warnings.get(1).line()).isEqualTo(5);
        assertThat(warnings.get(1).column()).isEqualTo(5);
        assertThat(warnings.get(1).message()).isEqualTo("Unrecognized config option 'process.cpu'");

        warnings = getWarnings("""
            profiles {
                test {
                    wokDir = 'work'
                    workDir = 'work'

                    process {
                        cpu = 2
                        cpus = 2
                    }
                }
            }
            """);
        assertThat(warnings).hasSize(2);
        assertThat(warnings.get(0).line()).isEqualTo(3);
        assertThat(warnings.get(0).column()).isEqualTo(9);
        assertThat(warnings.get(0).message()).isEqualTo("Unrecognized config option 'wokDir'");
        assertThat(warnings.get(1).line()).isEqualTo(7);
        assertThat(warnings.get(1).column()).isEqualTo(13);
        assertThat(warnings.get(1).message()).isEqualTo("Unrecognized config option 'process.cpu'");
    }

    @Test
    void doNotReportProcessSelectorsAsUnrecognized() {
        var warnings = getWarnings("""
            process {
                withLabel:'foobar' {
                    cpus = 2
                }
                withName:'foobar' {
                    cpus = 2
                }
                withName:'.*TASK.*' {
                    cpus = 2
                }
            }
            """);
        assertThat(warnings).isEmpty();
    }

    @Test
    void reportWarningForInvalidType() {
        var warnings = getWarnings("""
            process.cpus = '2'
            """);
        assertThat(warnings).hasSize(1);
        assertThat(warnings.get(0).line()).isEqualTo(1);
        assertThat(warnings.get(0).column()).isEqualTo(1);
        assertThat(warnings.get(0).message()).isEqualTo("Config option 'process.cpus' with type Integer cannot be assigned to value with type String");

        warnings = getWarnings("""
            process.cpus = 2
            process.cpus = '2'.toInteger()
            """);
        assertThat(warnings).isEmpty();

        warnings = getWarnings("""
            trace.fields = true
            """);
        assertThat(warnings).hasSize(1);
        assertThat(warnings.get(0).line()).isEqualTo(1);
        assertThat(warnings.get(0).column()).isEqualTo(1);
        assertThat(warnings.get(0).message()).isEqualTo("Config option 'trace.fields' cannot be assigned to value with type Boolean -- valid types are: List<String>, String");
    }

    @Test
    void checkReturnTypeForDynamicConfigSettings() {
        var warnings = getWarnings("""
            process.cpus = { '2' }
            """);
        assertThat(warnings).hasSize(1);
        assertThat(warnings.get(0).line()).isEqualTo(1);
        assertThat(warnings.get(0).column()).isEqualTo(1);
        assertThat(warnings.get(0).message()).isEqualTo("Config option 'process.cpus' with type Integer cannot be assigned to value with type String");

        warnings = getWarnings("""
            process.cpus = { 2 * task.attempt }
            """);
        assertThat(warnings).isEmpty();
    }

}
