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
package nextflow.lsp.services.script;

import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

import nextflow.lang.ast.Block;
import nextflow.lang.ast.Decl;
import nextflow.lang.ast.Directive;
import nextflow.lang.ast.Expr;
import nextflow.lang.ast.Name;
import nextflow.lang.ast.Node;
import nextflow.lang.ast.Nodes;
import nextflow.lang.ast.Param;
import nextflow.lang.ast.ScriptFile;
import nextflow.lang.ast.Section;
import nextflow.lang.ast.Stmt;
import nextflow.lang.ast.TypeRef;
import nextflow.lang.format.Formatter;
import nextflow.lang.resolve.Symbol;
import nextflow.lang.types.Stdlib;
import nextflow.lang.types.Type;
import nextflow.lang.types.TypeDecl;
import nextflow.lsp.ast.CompletionHelper;
import nextflow.lsp.ast.Definition;
import nextflow.lsp.ast.Labels;
import nextflow.lsp.ast.Located;
import nextflow.lsp.ast.ScriptView;
import nextflow.lsp.services.CompletionProvider;
import nextflow.lsp.util.LanguageServerUtils;
import nextflow.lsp.util.Logger;
import org.eclipse.lsp4j.CompletionItem;
import org.eclipse.lsp4j.CompletionItemKind;
import org.eclipse.lsp4j.CompletionItemLabelDetails;
import org.eclipse.lsp4j.CompletionList;
import org.eclipse.lsp4j.InsertTextFormat;
import org.eclipse.lsp4j.InsertTextMode;
import org.eclipse.lsp4j.MarkupContent;
import org.eclipse.lsp4j.MarkupKind;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.TextEdit;
import org.eclipse.lsp4j.jsonrpc.messages.Either;

/**
 * Provide suggestions for an incomplete expression or statement
 * based on available definitions and the surrounding context in
 * the AST.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 * @author Jordi Deu-Pons <jordi@jordeu.net>
 */
public class ScriptCompletionProvider implements CompletionProvider {

    private static final Stdlib STDLIB = Stdlib.standard();

    private static final List<CompletionItem> DECLARATION_SNIPPETS = scriptDeclarationSnippets();

    private static Logger log = Logger.getInstance();

    private ScriptView ast;
    private boolean extended;
    private URI uri;
    private CompletionHelper ch;

    public ScriptCompletionProvider(ScriptView ast, int maxItems, boolean extended) {
        this.ast = ast;
        this.extended = extended;
        this.ch = new CompletionHelper(maxItems);
    }

    @Override
    public Either<List<CompletionItem>, CompletionList> completion(TextDocumentIdentifier textDocument, Position position) {
        if( ast == null ) {
            log.error("ast cache is empty while providing completions");
            return Either.forLeft(Collections.emptyList());
        }

        this.uri = URI.create(textDocument.getUri());
        if( !ast.hasAST(uri) || ast.getResolution(uri) == null )
            return Either.forLeft(Collections.emptyList());

        var nodeStack = ast.getNodesAtPosition(uri, position);
        if( nodeStack.size() <= 1 || isStatementDeclaration(nodeStack) )
            return Either.forLeft(DECLARATION_SNIPPETS);

        // a type annotation is completed as the param that it declares
        var typeRefs = 0;
        while( typeRefs < nodeStack.size() && nodeStack.get(typeRefs) instanceof TypeRef )
            typeRefs++;
        if( typeRefs > 0 && nodeStack.get(typeRefs) instanceof Param )
            nodeStack = nodeStack.subList(typeRefs, nodeStack.size());

        var offset = LanguageServerUtils.toOffset(ast.getSource(uri), position);
        var offsetNode = nodeStack.get(0);
        var declarationNode = nodeStack.get(nodeStack.size() - 2);

        // TODO(java21): pattern switch
        if( offsetNode instanceof Expr.Ident ident ) {
            // e.g. "foo "
            //          ^
            var namePrefix = prefix(ident.name(), ident.span().start(), offset);
            log.debug("completion variable -- '" + namePrefix + "'");
            addItemsFromScope(offsetNode, namePrefix, declarationNode);
        }
        else if( offsetNode instanceof Expr.Call call && isOnName(call.name(), call.receiver(), offset) ) {
            var namePrefix = prefix(call.name(), offset);
            log.debug("completion method call -- '" + namePrefix + "'");
            if( call.receiver() == null ) {
                // e.g. "foo ()"
                //          ^
                addItemsFromScope(offsetNode, namePrefix, declarationNode);
            }
            else {
                // e.g. "foo.bar ()"
                //              ^
                addItemsFromObjectScope(call.receiver(), true, namePrefix);
            }
        }
        else if( offsetNode instanceof Expr.Property pe && isOnName(pe.name(), pe.receiver(), offset) ) {
            // e.g. "foo.bar "
            //              ^
            var namePrefix = prefix(pe.name(), offset);
            log.debug("completion property -- '" + namePrefix + "'");
            addItemsFromObjectScope(pe.receiver(), false, namePrefix);
        }
        else if( offsetNode instanceof Directive directive && isOnName(directive.name(), null, offset) ) {
            // e.g. "cpu"
            //          ^
            var namePrefix = prefix(directive.name(), offset);
            log.debug("completion directive -- '" + namePrefix + "'");
            addItemsFromScope(offsetNode, namePrefix, declarationNode);
        }
        else if( offsetNode instanceof Expr.New ) {
            // e.g. "new Foo ()"
            //              ^
            log.debug("completion constructor call");
        }
        else if( offsetNode instanceof Param param && nodeStack.get(1) instanceof Stmt.VarDecl ) {
            // e.g. "def foo "
            //              ^
            var namePrefix = param.name().text();
            log.debug("completion variable declaration -- '" + namePrefix + "'");
            addItemsFromScope(offsetNode, namePrefix, declarationNode);
        }
        else if( offsetNode instanceof Param && (nodeStack.get(1) instanceof Section.Take || nodeStack.get(1) instanceof Section.Input) ) {
            // e.g. "take: foo "
            //                ^
            log.debug("completion take or input declaration");
            addItemsFromScope(null, "", declarationNode);
        }
        else if( offsetNode instanceof Param && nodeStack.get(1) instanceof Expr.Closure ) {
            // e.g. "{ foo -> "
            //            ^
            log.debug("completion closure param");
            addItemsFromScope(nodeStack.get(2), "", declarationNode);
        }
        else if( directiveAt(offsetNode, offset) != null ) {
            // e.g. a blank line between two process directives
            log.debug("completion between directives");
            addItemsFromScope(directiveAt(offsetNode, offset), "", declarationNode);
        }
        else if( precedingSection(offsetNode, offset) != null ) {
            // e.g. a blank line after the main body of a workflow
            log.debug("completion after section");
            var body = bodyOf(precedingSection(offsetNode, offset));
            addItemsFromScope(body, "", declarationNode);
        }
        else if( isDeclarationHeader(nodeStack) ) {
            // e.g. "process FOO "
            //                  ^
            log.debug("completion " + offsetNode.getClass().getSimpleName() + " of declaration");
            addItemsFromScope(null, "", declarationNode);
        }
        else if( offsetNode instanceof Expr.Closure closure ) {
            // e.g. a blank line after the last statement of a closure,
            // which is outside of its body, or the end of the closure
            log.debug("completion closure");
            var node = offset >= closure.span().end() ? nodeStack.get(1) : closure.body() != null ? closure.body() : closure;
            addItemsFromScope(node, "", declarationNode);
        }
        else {
            log.debug("completion " + offsetNode.getClass().getSimpleName());
            var body = bodyOf(offsetNode);
            addItemsFromScope(body != null ? body : offsetNode, "", declarationNode);
        }

        if( isTopLevelName(nodeStack) ) {
            for( var snippet : DECLARATION_SNIPPETS )
                ch.addItem(snippet);
        }

        return ch.isIncomplete()
            ? Either.forRight(new CompletionList(true, ch.getItems()))
            : Either.forLeft(ch.getItems());
    }

    /**
     * Get a directive of a process or agent, if a position is between its
     * first and last directives.
     */
    private static Directive directiveAt(Node node, int offset) {
        List<Directive> directives;
        if( node instanceof Decl.Process process )
            directives = process.directives();
        else if( node instanceof Decl.Agent agent )
            directives = agent.directives();
        else
            return null;
        if( directives.isEmpty() )
            return null;
        var first = directives.get(0);
        var last = directives.get(directives.size() - 1);
        return first.span().start() <= offset && offset <= last.span().end() ? first : null;
    }

    /**
     * Get the section of a definition that ends before a position in the
     * definition, if the position is between two of its sections.
     */
    private static Section precedingSection(Node node, int offset) {
        if( !(node instanceof Decl) )
            return null;
        var result = new Section[1];
        Nodes.forEachChild(node, (child) -> {
            if( child instanceof Section section && section.span().end() <= offset )
                result[0] = section;
            else if( child != null && !(child instanceof Section) && child.span().end() <= offset )
                result[0] = null;
        });
        return result[0];
    }

    /**
     * Get the body of a section, whose variables are in scope also on
     * its label, or else the node itself.
     */
    private static Node bodyOf(Node node) {
        // TODO(java21): pattern switch
        if( node instanceof Section.Main s )
            return s.body();
        if( node instanceof Section.Script s )
            return s.body();
        if( node instanceof Section.Exec s )
            return s.body();
        if( node instanceof Section.Shell s )
            return s.body();
        if( node instanceof Section.Stub s )
            return s.body();
        if( node instanceof Section.OnComplete s )
            return s.body();
        if( node instanceof Section.OnError s )
            return s.body();
        if( node instanceof Section.Prompt s )
            return s.body();
        return node;
    }

    /**
     * Check whether a position is in an incomplete or legacy statement at
     * the top level, or on the header of the output block, where the
     * declaration snippets are offered as at the top level.
     */
    private static boolean isStatementDeclaration(List<Node> nodeStack) {
        var declarationNode = nodeStack.get(nodeStack.size() - 2);
        return declarationNode instanceof Decl.LegacyParam
            || declarationNode instanceof Decl.Error
            || (declarationNode instanceof Decl.FeatureFlag ff && ff.name().isMissing())
            || (declarationNode instanceof Decl.Output && nodeStack.size() == 2);
    }

    /**
     * Check whether a position is on a name typed at the top level among
     * the declarations of a script, which can be the start of a
     * declaration.
     */
    private static boolean isTopLevelName(List<Node> nodeStack) {
        var declarationNode = nodeStack.get(nodeStack.size() - 2);
        return declarationNode instanceof Decl.Snippet
            && nodeStack.size() <= 5
            && nodeStack.get(0) instanceof Expr.Ident
            && nodeStack.get(1) instanceof Stmt.ExprStmt
            && hasDeclarations((ScriptFile) nodeStack.get(nodeStack.size() - 1));
    }

    private static boolean hasDeclarations(ScriptFile root) {
        return root.decls().stream().anyMatch(d -> !(d instanceof Decl.Snippet || d instanceof Decl.Error));
    }

    /**
     * Check whether a position is in a declaration but not in any of its
     * bodies or sections, e.g. on its name or its params, where there are
     * no variables in scope.
     */
    private static boolean isDeclarationHeader(List<Node> nodeStack) {
        var offsetNode = nodeStack.get(0);
        if( nodeStack.size() == 2 )
            return true;
        return nodeStack.size() == 3
            && !(offsetNode instanceof Block || offsetNode instanceof Section || offsetNode instanceof Directive);
    }

    /**
     * Check whether an offset is on the name of a call, property or
     * directive: anywhere after the dot of a member and up to the end of
     * its name, which can be missing or on the next line, or else on the
     * name itself.
     */
    private boolean isOnName(Name name, Expr receiver, int offset) {
        if( receiver != null ) {
            var dot = ast.getSource(uri).text().indexOf('.', receiver.span().end());
            return dot != -1 && offset > dot && (name.isMissing() || offset <= name.span().end());
        }
        return name.span().start() <= offset && offset <= name.span().end();
    }

    /**
     * Get the name that completion items must start with: the name at the
     * offset, or none if the name is after the offset (e.g. on the next
     * line after a dot).
     */
    private static String prefix(Name name, int offset) {
        return prefix(name.text(), name.span().start(), offset);
    }

    private static String prefix(String name, int start, int offset) {
        return offset < start ? "" : name;
    }

    private void addItemsFromObjectScope(Expr receiver, boolean methodsOnly, String namePrefix) {
        var module = ast.getModule(uri);
        var analysis = ast.getAnalysis(uri);
        var resolution = ast.getResolution(uri);

        var classDecl = CompletionHelper.classDecl(resolution.refs().get(unparen(receiver)));
        if( classDecl != null ) {
            ch.addMembers(classDecl, true, methodsOnly, namePrefix);
            return;
        }

        var schemaParams = schemaParams(receiver);
        if( schemaParams != null ) {
            ch.addMembers(schemaParams, false, methodsOnly, namePrefix);
            return;
        }

        if( module == null || analysis == null )
            return;
        Type type;
        try {
            type = analysis.typeOf(module, receiver);
        }
        catch( RuntimeException e ) {
            // the analysis does not have the module of this build
            return;
        }
        ch.addMembers(STDLIB, type, methodsOnly, namePrefix);
    }

    private static Expr unparen(Expr expr) {
        while( expr instanceof Expr.Paren p )
            expr = p.expr();
        return expr;
    }

    /**
     * Get the params of the parameter schema, if the expression is
     * {@code params} in a script with a parameter schema.
     */
    private TypeDecl schemaParams(Expr receiver) {
        if( !(receiver instanceof Expr.Ident ident) || !"params".equals(ident.name()) )
            return null;
        if( !(ast.getResolution(uri).refs().get(ident) instanceof Symbol.Builtin) )
            return null;
        var schema = ast.getParameterSchema(uri);
        if( schema == null || !(schema.paramsType() instanceof Type.ClassType ct) )
            return null;
        return ct.decl();
    }

    /**
     * Add the names in the scope of a node, if any, and the script
     * declarations.
     *
     * @param node the node whose scope to add, or null
     * @param namePrefix
     * @param declarationNode
     */
    private void addItemsFromScope(Node node, String namePrefix, Node declarationNode) {
        if( node != null ) {
            var module = ast.getModule(uri);
            var analysis = ast.getAnalysis(uri);
            var resolution = ast.getResolution(uri);
            var scope = resolution.scopeAt(ast.getParents(uri), node);
            ch.addItemsFromScope(scope, (local) -> {
                try {
                    return analysis != null ? analysis.typeOf(module, local) : null;
                }
                catch( RuntimeException e ) {
                    return null;
                }
            }, namePrefix);
            addLocalDeclarations(namePrefix);
        }
        addTypes(namePrefix);

        if( !extended ) {
            addIncludedMethods(namePrefix);
            return;
        }
        if( declarationNode instanceof Decl.Function || declarationNode instanceof Decl.Process || declarationNode instanceof Decl.Output ) {
            addExternalMethods(Decl.Function.class, namePrefix);
        }
        if( declarationNode instanceof Decl.Workflow || declarationNode instanceof Decl.UnnamedWorkflow || declarationNode instanceof Decl.Snippet ) {
            addExternalMethods(Decl.Function.class, namePrefix);
            addExternalMethods(Decl.Process.class, namePrefix);
            addExternalMethods(Decl.Workflow.class, namePrefix);
        }
    }

    /**
     * Add the functions, processes and workflows declared in the script.
     */
    private void addLocalDeclarations(String namePrefix) {
        for( var decl : ast.getScriptFile(uri).decls() ) {
            if( !(decl instanceof Decl.Function || decl instanceof Decl.Process || decl instanceof Decl.Workflow) )
                continue;
            var name = nameOf(decl);
            if( name == null || name.isMissing() || !name.text().startsWith(namePrefix) )
                continue;
            var item = new CompletionItem(name.text());
            item.setKind(CompletionItemKind.Function);
            item.setLabelDetails(declarationLabelDetails(decl));
            setLabelAndDocumentation(item, uri, decl, name);
            if( !ch.addItem(item) )
                break;
        }
    }

    private CompletionItemLabelDetails declarationLabelDetails(Decl decl) {
        var result = new CompletionItemLabelDetails();
        if( decl instanceof Decl.Process ) {
            result.setDescription("process");
        }
        else if( decl instanceof Decl.Workflow ) {
            result.setDescription("workflow");
        }
        else if( decl instanceof Decl.Function fn ) {
            result.setDetail("(" + fn.params().stream().map(ScriptCompletionProvider::paramLabel).collect(Collectors.joining(", ")) + ")");
            var typing = ast.getTyping(uri);
            var returnType = typing != null ? typing.returnTypes().get(fn) : null;
            if( returnType != null && returnType != Type.UNKNOWN && returnType != Type.OBJECT && returnType != Type.VOID )
                result.setDescription(returnType.display());
            else if( fn.returnType() != null && !fn.legacyReturnType() )
                result.setDescription(Formatter.format(fn.returnType()));
        }
        return result;
    }

    private static String paramLabel(Param param) {
        return param.type() != null && !param.legacyType()
            ? param.name().text() + ": " + Formatter.format(param.type())
            : param.name().text();
    }

    /**
     * Add the records and enums declared in the script.
     */
    private void addTypes(String namePrefix) {
        for( var decl : ast.getScriptFile(uri).decls() ) {
            if( !(decl instanceof Decl.RecordType || decl instanceof Decl.EnumType) )
                continue;
            var name = nameOf(decl);
            if( name == null || name.isMissing() || !name.text().startsWith(namePrefix) )
                continue;
            var item = new CompletionItem(name.text());
            item.setKind(decl instanceof Decl.EnumType ? CompletionItemKind.Enum : CompletionItemKind.Class);
            var context = Labels.Context.of(ast, uri);
            item.setDocumentation(markdown(Labels.documentation(new Definition.Source(uri, decl, name), context)));
            if( !ch.addItem(item) )
                break;
        }
    }

    private void addIncludedMethods(String namePrefix) {
        var resolution = ast.getResolution(uri);
        for( var include : ast.getIncludes(uri) ) {
            for( var entry : include.names() ) {
                var symbol = resolution.refs().get(entry);
                Decl decl;
                URI target;
                if( symbol instanceof Symbol.TopLevel tl && !tl.isType() ) {
                    decl = tl.decl();
                    target = tl.module().uri();
                }
                else if( symbol instanceof Symbol.PipelinePart pp && pp.isWorkflow() ) {
                    decl = pp.decl();
                    target = pp.module().uri();
                }
                else {
                    continue;
                }

                var name = entry.alias() != null ? entry.alias() : entry.name();
                if( name.isMissing() || !name.text().startsWith(namePrefix) )
                    continue;

                var labelDetails = new CompletionItemLabelDetails();
                labelDetails.setDescription(getIncludeSource(target));

                var item = new CompletionItem(name.text());
                item.setKind(CompletionItemKind.Function);
                item.setLabelDetails(labelDetails);
                if( symbol instanceof Symbol.PipelinePart ) {
                    var context = Labels.Context.of(ast, target);
                    if( context != null )
                        item.setDetail(Labels.entryWorkflowLabel(context, name.text()));
                }
                else {
                    setLabelAndDocumentation(item, target, decl, nameOf(decl));
                }

                if( !ch.addItem(item) )
                    return;
            }
        }
    }

    private <T extends Decl> void addExternalMethods(Class<T> type, String namePrefix) {
        var addIncludeRange = getAddIncludeRange();

        for( var located : ast.getDeclarations(type) ) {
            if( located.uri().equals(uri) )
                continue;
            var name = nameOf(located.node());
            if( name == null || name.isMissing() || !name.text().startsWith(namePrefix) )
                continue;

            var labelDetails = new CompletionItemLabelDetails();
            labelDetails.setDescription(getIncludeSource(located.uri()));

            var item = new CompletionItem(name.text());
            item.setKind(CompletionItemKind.Function);
            item.setLabelDetails(labelDetails);
            setLabelAndDocumentation(item, located.uri(), located.node(), name);

            if( !isIncluded(located) ) {
                var textEdit = createAddIncludeTextEdit(addIncludeRange, name.text(), located.uri());
                item.setAdditionalTextEdits( List.of(textEdit) );
            }

            if( !ch.addItem(item) )
                break;
        }
    }

    private void setLabelAndDocumentation(CompletionItem item, URI target, Decl decl, Name name) {
        var definition = new Definition.Source(target, decl, name);
        var context = Labels.Context.of(ast, target);
        item.setDetail(Labels.label(definition, context));
        item.setDocumentation(markdown(Labels.documentation(definition, context)));
    }

    /**
     * Check whether a declaration of another script is included by
     * the script, by the name it declares.
     */
    private boolean isIncluded(Located<? extends Decl> located) {
        var resolution = ast.getResolution(uri);
        var name = nameOf(located.node()).text();
        for( var include : ast.getIncludes(uri) ) {
            for( var entry : include.names() ) {
                if( resolution.refs().get(entry) instanceof Symbol.TopLevel tl
                        && tl.module().uri().equals(located.uri())
                        && tl.decl().getClass() == located.node().getClass()
                        && name.equals(nameOf(tl.decl()).text()) )
                    return true;
            }
        }
        return false;
    }

    private Range getAddIncludeRange() {
        var includes = ast.getIncludes(uri);
        if( includes.isEmpty() ) {
            var line = ast.getScriptFile(uri).shebang() != null ? 1 : 0;
            return new Range(new Position(line, 0), new Position(line, 0));
        }
        var lastInclude = includes.get(includes.size() - 1);
        var lastIncludeRange = LanguageServerUtils.toRange(ast.getSource(uri), lastInclude.span());
        var includeLine = lastIncludeRange != null ? lastIncludeRange.getEnd().getLine() + 1 : 0;
        return new Range(new Position(includeLine, 0), new Position(includeLine, 0));
    }

    private TextEdit createAddIncludeTextEdit(Range range, String name, URI target) {
        var newText = new StringBuilder()
            .append("include { ")
            .append(name)
            .append(" } from '")
            .append(getIncludeSource(target))
            .append("'\n")
            .toString();
        return new TextEdit(range, newText);
    }

    private String getIncludeSource(URI target) {
        var source = Path.of(uri).getParent().relativize(Path.of(target)).toString();
        return source.startsWith(".")
            ? source
            : "./" + source;
    }

    private static Name nameOf(Node node) {
        // TODO(java21): pattern switch
        if( node instanceof Decl.Function d )
            return d.name();
        if( node instanceof Decl.Process d )
            return d.name();
        if( node instanceof Decl.Workflow d )
            return d.name();
        if( node instanceof Decl.RecordType d )
            return d.name();
        if( node instanceof Decl.EnumType d )
            return d.name();
        return null;
    }

    private static MarkupContent markdown(String value) {
        return value != null
            ? new MarkupContent(MarkupKind.MARKDOWN, value)
            : null;
    }

    private static List<CompletionItem> scriptDeclarationSnippets() {
        var snippets = new ArrayList<Snippet>();

        snippets.add(new Snippet(
            "shebang",
            """
            Shebang declaration:

            ```sh
            #!/usr/bin/env nextflow
            ```
            """,
            "#!/usr/bin/env nextflow\n\n"
        ));
        snippets.add(new Snippet(
            "include",
            """
            Include declaration:

            ```nextflow
            include { HELLO } from './hello.nf'
            ```

            [Read more](https://nextflow.io/docs/latest/module.html#module-inclusion)
            """,
            "include { $1 } from './$2'"
        ));
        snippets.add(new Snippet(
            "def",
            """
            Function definition:

            ```nextflow
            def greet(greeting, name) {
                println "${greeting}, ${name}!"
            }
            ```

            [Read more](https://nextflow.io/docs/latest/script.html#functions)
            """,
            """
            def $1($2) {
                $3
            }
            """
        ));
        snippets.add(new Snippet(
            "process",
            """
            Process definition:

            ```nextflow
            process HELLO {
                input:
                val message

                output:
                stdout

                script:
                \"\"\"
                echo '$message world!'
                \"\"\"
            }
            ```

            [Read more](https://nextflow.io/docs/latest/process.html)
            """,
            """
            process $1 {
                input:
                ${2|val,path,env,stdin,tuple|} ${3:identifier}

                output:
                ${4|val,path,env,stdout,tuple|} ${5:identifier}

                script:
                \"\"\"
                $6
                \"\"\"

                stub:
                \"\"\"
                $7
                \"\"\"
            }
            """
        ));
        snippets.add(new Snippet(
            "workflow",
            """
            Workflow definition:

            ```nextflow
            workflow MY_FLOW {
                take:
                input

                main:
                input | view | set { output }

                emit:
                output
            }
            ```

            [Read more](https://nextflow.io/docs/latest/workflow.html)
            """,
            """
            workflow $1 {
                take:
                $2

                main:
                $3

                emit:
                $4
            }
            """
        ));
        snippets.add(new Snippet(
            "workflow <entry>",
            """
            Entry workflow definition:

            ```nextflow
            workflow {
                Channel.of('Bonjour', 'Ciao', 'Hello', 'Hola') | view { v -> "$v world!" }
            }
            ```

            [Read more](https://nextflow.io/docs/latest/workflow.html)
            """,
            """
            workflow {
                $1
            }
            """
        ));
        snippets.add(new Snippet(
            "output",
            """
            Output block for configuring publish targets:

            ```nextflow
            output {
                'fastq' {
                    path 'samples'
                    index {
                        path 'index.csv'
                    }
                }
            }
            ```

            [Read more](https://nextflow.io/docs/latest/workflow.html#workflow-output-def)
            """,
            """
            output {
                $1
            }
            """
        ));

        STDLIB.featureFlags().forEach((name, property) -> {
            if( property.description() == null )
                return;
            snippets.add(new Snippet(
                name,
                property.description(),
                name + " = "
            ));
        });

        var result = new ArrayList<CompletionItem>();
        for( var snippet : snippets ) {
            var item = new CompletionItem(snippet.name());
            item.setKind(CompletionItemKind.Snippet);
            item.setDocumentation(new MarkupContent(MarkupKind.MARKDOWN, Labels.description(snippet.documentation())));
            item.setInsertText(Labels.description(snippet.insertText()));
            item.setInsertTextFormat(InsertTextFormat.Snippet);
            item.setInsertTextMode(InsertTextMode.AdjustIndentation);
            result.add(item);
        }
        return result;
    }

    private static record Snippet(
        String name,
        String documentation,
        String insertText
    ) {}

}
