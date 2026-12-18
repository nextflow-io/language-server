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

import nextflow.lang.ast.Decl;
import nextflow.lang.ast.Expr;
import nextflow.lang.ast.ScriptFile;
import nextflow.lsp.TestServer;
import nextflow.lsp.TestWorkspace;
import nextflow.lsp.ast.EntryDiagnostic;
import nextflow.lsp.ast.Located;
import nextflow.lsp.ast.ProjectView;
import nextflow.lsp.ast.ScriptView;
import org.eclipse.lsp4j.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import static nextflow.lsp.TestUtils.thrownOnAnotherThread;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests for the provider-facing views of a project.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
@ExtendWith(TestWorkspace.class)
class ProjectViewTest {

    static final String MAIN = """
        include { HELLO } from './mod.nf'

        workflow {
            HELLO() // say hello
        }
        """;

    static final String MOD = """
        process HELLO {
            script:
            'echo hello'
        }
        """;

    @Test
    void showBuiltScriptsOfTheProject() {
        var server = TestServer.start();
        server.write("main.nf", MAIN);
        server.write("mod.nf", MOD);
        server.writeAndNotify("nextflow.config", "process.cpus = 1\n");
        server.settle();
        var mainUri = server.path("main.nf").toUri();
        var modUri = server.path("mod.nf").toUri();
        server.call(Need.FILE, "main.nf", null, (context) -> {
            var project = context.project();
            var scripts = project.scripts().orElseThrow();
            assertThat(scripts.getUris()).containsExactly(mainUri, modUri);
            assertThat(scripts.getProjectDir()).isEqualTo(TestWorkspace.root());
            assertThat(scripts.hasAST(mainUri)).as("has AST of %s", mainUri).isTrue();
            assertThat(scripts.getScriptFile(server.path("unknown.nf").toUri())).isNull();
            assertThat(scripts.getIncludes(server.path("unknown.nf").toUri())).isEmpty();
            assertThat(scripts.getIncludes(mainUri)).hasSize(1);
            var process = scripts.getDeclarations(modUri, Decl.Process.class).get(0);
            assertThat(scripts.getDeclarations(Decl.Process.class)).containsExactly(new Located<>(modUri, process));
            assertThat(scripts.getResolution(mainUri)).isNotNull();
            assertThat(scripts.getAnalysis(mainUri)).isNotNull();
            // the config view doesn't have scripts
            assertThat(project.configView().getRoot(modUri)).isNull();
            assertThat(project.configView().getUris()).containsExactly(server.path("nextflow.config").toUri());
            return null;
        });
    }

    @Test
    void findTheNodesAtAPosition() {
        var server = TestServer.start();
        server.write("main.nf", MAIN);
        server.write("mod.nf", MOD);
        server.settle();
        var uri = server.path("main.nf").toUri();
        server.call(Need.FILE, "main.nf", null, (context) -> {
            var scripts = context.project().scriptView();
            var nodes = scripts.getNodesAtPosition(uri, new Position(3, 4));
            assertThat(nodes.get(0)).isInstanceOf(Expr.Call.class);
            assertThat(nodes.get(nodes.size() - 1)).isInstanceOf(ScriptFile.class);
            for( int i = 0; i + 1 < nodes.size(); i++ )
                assertThat(scripts.getParent(uri, nodes.get(i))).isSameAs(nodes.get(i + 1));
            // a node contains the position at its end
            assertThat(scripts.getNodeAtPosition(uri, new Position(3, 9))).isSameAs(nodes.get(0));
            assertThat(scripts.isCommentPosition(uri, new Position(3, 4))).as("comment at the call").isFalse();
            assertThat(scripts.isCommentPosition(uri, new Position(3, 16))).as("comment after the call").isTrue();
            return null;
        });
    }

    @Test
    void resolveNamesOfScriptWithSyntaxErrors() {
        var server = TestServer.start();
        server.write("mod.nf", MOD);
        server.open("main.nf", """
            include { HELLO } from './mod.nf'

            workflow {
                HELLO(
            }
            """);
        server.settle();
        var uri = server.path("main.nf").toUri();
        server.call(Need.FILE, "main.nf", null, (context) -> {
            var scripts = context.project().scriptView();
            assertThat(scripts.hasSyntaxErrors(uri)).as("has syntax errors").isTrue();
            assertThat(scripts.getDiagnostics(uri)).allMatch(EntryDiagnostic::syntax);
            assertThat(scripts.getTyping(uri)).isNull();
            var call = scripts.getNodeAtPosition(uri, new Position(3, 4));
            assertThat(call).isInstanceOf(Expr.Call.class);
            assertThat(scripts.getResolution(uri).refs().get(call)).isNotNull();
            return null;
        });
    }

    @Test
    void canonicaliseRequestUris() {
        var server = TestServer.start();
        server.write("main.nf", MAIN);
        server.write("mod.nf", MOD);
        server.settle();
        var raw = URI.create(TestWorkspace.root().toUri() + "sub/../mod.nf");
        server.call(Need.FILE, "main.nf", null, (context) -> {
            var scripts = context.project().scriptView();
            assertThat(scripts.hasAST(raw)).as("has AST of %s", raw).isTrue();
            assertThat(scripts.getDeclarations(raw, Decl.Process.class)).hasSize(1);
            return null;
        });
    }

    @Test
    void showConfigFilesForConfigRequests() {
        var server = TestServer.start();
        server.write("nextflow.config", "includeConfig 'missing.config'\n");
        server.settle();
        var uri = server.path("nextflow.config").toUri();
        server.call(Need.FILE, "nextflow.config", null, (context) -> {
            var project = context.project();
            assertThat(project.scripts()).isEmpty();
            var configs = project.configView();
            assertThat(configs.getConfigFile(uri)).isNotNull();
            assertThat(configs.getResolution(uri)).isNotNull();
            assertThat(configs.hasIncludeErrors(uri)).as("has include errors").isTrue();
            assertThat(configs.hasErrors(uri)).as("has errors").isTrue();
            assertThat(configs.hasSyntaxErrors(uri)).as("has syntax errors").isFalse();
            return null;
        });
    }

    @Test
    void showScriptsOfEveryProjectForProjectWideRequests() {
        var server = TestServer.start();
        server.write("main.nf", MAIN);
        server.write("mod.nf", MOD);
        server.settle();
        var roots = server.call(Need.ALL, null, List.<Path>of(), (context) -> {
            var result = new ArrayList<Path>();
            for( var project : context.allProjects() ) {
                assertThat(project.scripts()).isPresent();
                result.add(project.scripts().get().getProjectDir());
            }
            return result;
        });
        assertThat(roots).contains(TestWorkspace.root());
    }

    @Test
    void rejectViewAccessOutsideTheEngineThread() throws Exception {
        var server = TestServer.start();
        server.write("main.nf", MAIN);
        server.write("mod.nf", MOD);
        server.settle();
        var view = server.call(Need.FILE, "main.nf", (ScriptView) null, (context) -> context.project().scriptView());
        var project = server.call(Need.FILE, "main.nf", (ProjectView) null, RequestContext::project);
        for( Runnable access : List.<Runnable>of(view::getUris, () -> view.getRoot(null), () -> view.getDeclarations(Decl.class), project::scriptView, project::configView) )
            assertThat(thrownOnAnotherThread(access)).isInstanceOf(IllegalStateException.class);
    }

}
