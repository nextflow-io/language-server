/*
 * Copyright 2024-2026, Seqera Labs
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
package nextflow.lsp;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Specifies that the language server does not depend on Groovy: no Groovy
 * jar is on its runtime classpath, and no class of the server or its
 * dependencies (the contents of the shadow jar) references Groovy.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
class GroovyFreeTest {

    /**
     * Class references in bytecode use slashes, so string constants such as
     * {@code "*.groovy"} do not match.
     */
    static final List<String> FORBIDDEN = List.of(
        "groovy/",
        "org/codehaus/groovy/"
    );

    /** The runtime classpath of the main source set, set by the build. */
    static List<Path> runtimeClasspath() {
        var value = System.getProperty("runtime.classpath");
        assertThat(value).as("system property runtime.classpath").isNotBlank();
        return Stream.of(value.split(File.pathSeparator)).map(Path::of).filter(Files::exists).toList();
    }

    @Test
    void runtimeClasspathHasNoGroovyJar() {
        var classpath = runtimeClasspath();

        assertThat(classpath).isNotEmpty();
        assertThat(classpath)
            .map(p -> p.getFileName().toString())
            .anyMatch(name -> name.startsWith("nf-lang-"))
            .noneMatch(name -> name.startsWith("groovy"));
    }

    @Test
    void classesDoNotReferenceGroovy() throws IOException {
        var offending = new ArrayList<String>();
        var server = 0;
        var checked = 0;
        for( var entry : runtimeClasspath() ) {
            try( var fs = Files.isDirectory(entry) ? null : FileSystems.newFileSystem(entry);
                 var files = Files.walk(fs != null ? fs.getPath("/") : entry) ) {
                for( var file : files.filter(GroovyFreeTest::isChecked).toList() ) {
                    var bytes = new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1);
                    for( var name : FORBIDDEN ) {
                        if( bytes.contains(name) )
                            offending.add(entry.getFileName() + "!" + file + " references " + name);
                    }
                    if( file.toString().contains("nextflow/lsp/") )
                        server++;
                    checked++;
                }
            }
        }

        assertThat(offending).isEmpty();
        assertThat(server).isGreaterThan(100);
        assertThat(checked).isGreaterThan(1000);
    }

    @Test
    void groovyCannotBeLoadedInTheTestJvm() {
        assertThatThrownBy(() -> Class.forName("groovy.lang.GroovyObject"))
            .isInstanceOf(ClassNotFoundException.class);
    }

    private static boolean isChecked(Path file) {
        var name = file.toString();
        return Files.isRegularFile(file) && (name.endsWith(".class") || name.contains("META-INF/services/"));
    }
}
