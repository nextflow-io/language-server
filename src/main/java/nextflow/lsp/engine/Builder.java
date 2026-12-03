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

import java.io.IOException;
import java.net.URI;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

import nextflow.config.spec.SpecNode;
import nextflow.lang.analysis.ScriptAnalysis;
import nextflow.lang.ast.ConfigStmt;
import nextflow.lang.ast.Decl;
import nextflow.lang.ast.Expr;
import nextflow.lang.parse.ParseResult;
import nextflow.lang.resolve.ConfigModule;
import nextflow.lang.resolve.ConfigResolver;
import nextflow.lang.resolve.IncludePaths;
import nextflow.lang.resolve.LibIndex;
import nextflow.lang.resolve.Module;
import nextflow.lang.resolve.PluginFunctions;
import nextflow.lang.resolve.Resolution;
import nextflow.lang.resolve.SourceLoader;
import nextflow.lang.types.MethodDecl;
import nextflow.lang.types.Stdlib;
import nextflow.lang.types.Type;
import nextflow.lang.types.Typing;
import nextflow.lsp.ast.EntryDiagnostic;
import nextflow.lsp.services.config.ConfigSpecVisitor;
import nextflow.lsp.services.script.ParameterSchemaVisitor;
import nextflow.lsp.services.script.ResolvePluginIncludeVisitor;
import nextflow.lsp.spec.ParameterSchema;
import nextflow.lsp.spec.PluginRef;
import nextflow.lsp.spec.PluginSpec;
import nextflow.module.spi.RemoteModuleResolver;
import org.eclipse.lsp4j.MessageType;

/**
 * Builds a dependency-closed batch of entries of one project.
 *
 * Every entry in the batch is re-parsed from its current text and
 * analysed from scratch, so that its AST always reflects one
 * complete build. Files are read and parsed in parallel on the read
 * pool; everything else runs on the engine thread, because analysis
 * reads across files and is not thread-safe.
 *
 * The scripts of a batch are analysed together by a new nf-lang
 * analysis, with the parsed scripts that they include (transitively)
 * from outside of the batch, which are fresh, so that nf-lang never
 * reads a file itself.
 *
 * An exception while building one file is contained to that file,
 * which gets an internal error instead of its analysis results.
 *
 * Engine-confined.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
final class Builder {

    /**
     * The result of a build.
     *
     * @param built the entries that were built, in build order
     * @param removed the URIs of entries that were removed
     */
    record Result(List<FileEntry> built, Set<URI> removed) {
        Set<URI> touched() {
            var result = new TreeSet<URI>(removed);
            for( var entry : built )
                result.add(entry.uri);
            return result;
        }
    }

    static final String MAIN_CONFIG = "nextflow.config";

    private static final Stdlib STDLIB = Stdlib.standard();

    // nf-lang reads only the scripts that the build supplies
    private static final SourceLoader NO_SOURCES = (path) -> null;

    private final Workspace workspace;

    // called with each script of an analysis before it runs, so that tests can inject failures
    Consumer<Module> beforeAnalysis = (module) -> {};

    Builder(Workspace workspace) {
        this.workspace = workspace;
    }

    /**
     * Build a batch of entries, plus any dependencies that are
     * discovered along the way and are not fresh.
     *
     * @param project
     * @param initial
     */
    Result build(Project project, Collection<FileEntry> initial) {
        return new Build(project).run(initial);
    }

    /**
     * Mark the entries of a batch that failed as a whole as built,
     * with an internal error and no AST, so that they are rebuilt
     * on their next input change rather than in a loop.
     *
     * @param project
     * @param batch
     * @param error
     */
    void fail(Project project, Collection<FileEntry> batch, Throwable error) {
        for( var entry : batch ) {
            if( project.entry(entry.uri) != entry )
                continue;
            project.releaseBuild(entry);
            entry.builtText = null;
            entry.otherInputChanged = false;
            entry.diagnostics = List.of();
            entry.internalError = error;
            entry.depStamps = Map.of();
            entry.pluginLookups = Set.of();
            entry.stamp = workspace.nextSeq();
            entry.builtInputVersion = entry.inputVersion;
        }
    }

    /**
     * A file after parsing.
     */
    private static final class Parsed {
        final FileEntry entry;
        final long inputVersion;
        final Integer documentVersion;
        String text;
        Module module;
        ConfigModule config;
        boolean missing;
        IOException readError;
        Throwable internalError;
        // every path that an include could resolve to
        final Set<URI> candidates = new TreeSet<>();
        // the candidates that exist, which are built first
        final Set<URI> targets = new TreeSet<>();
        final Set<PluginRef> pluginLookups = new LinkedHashSet<>();
        final List<PluginRef> pluginRefs = new ArrayList<>();
        boolean hasPluginInclude;
        // the parameter schema next to a script to which it applies, or null
        ParameterSchema schema;
        // the config spec of a config file, with the scopes of its plugins
        SpecNode.Scope spec;
        Type.RecordType params;
        List<EntryDiagnostic> diagnostics = List.of();
        ScriptAnalysis analysis;
        Resolution resolution;
        Typing typing;

        Parsed(FileEntry entry, long inputVersion, Integer documentVersion) {
            this.entry = entry;
            this.inputVersion = inputVersion;
            this.documentVersion = documentVersion;
        }

        boolean hasAst() {
            return module != null || config != null;
        }

        boolean isAnalysable() {
            return hasAst() && internalError == null;
        }
    }

    private final class Build {

        private final Project project;

        private final Map<URI, Parsed> batch = new LinkedHashMap<>();

        // the parsed scripts of the batch, by identity, once analysed
        private Map<Module, Parsed> batchModules;

        // text read while checking for unchanged files
        private final Map<URI, String> texts = new LinkedHashMap<>();

        Build(Project project) {
            this.project = project;
        }

        Result run(Collection<FileEntry> initial) {
            var kept = keepUnchanged(initial);

            // parse and discover dependencies until the batch is closed
            var pending = new ArrayList<FileEntry>();
            for( var entry : initial ) {
                if( kept.contains(entry) || project.isFresh(entry) )
                    continue;
                if( !batch.containsKey(entry.uri) && project.entry(entry.uri) == entry ) {
                    batch.put(entry.uri, null);
                    pending.add(entry);
                }
            }
            while( !pending.isEmpty() ) {
                for( var parsed : parseAll(pending) )
                    batch.put(parsed.entry.uri, parsed);
                var next = new ArrayList<FileEntry>();
                for( var entry : pending ) {
                    var parsed = batch.get(entry.uri);
                    if( parsed.isAnalysable() )
                        discover(parsed, next);
                }
                pending = next;
            }

            var order = postOrder();
            var removed = new TreeSet<URI>();
            var built = new ArrayList<FileEntry>(kept);
            var analysed = new ArrayList<Parsed>();
            for( var parsed : order ) {
                if( parsed.missing )
                    removed.add(parsed.entry.uri);
                else
                    analysed.add(parsed);
            }

            // analyse configs first, so that scripts see their plugins
            for( var parsed : analysed ) {
                if( parsed.entry.kind == FileKind.CONFIG )
                    contained(parsed, "analysing", () -> analyseConfig(parsed));
            }
            var scripts = analysed.stream()
                .filter(parsed -> parsed.entry.kind == FileKind.SCRIPT && parsed.isAnalysable())
                .toList();
            analyseScripts(scripts);
            for( var parsed : scripts )
                contained(parsed, "checking", () -> checkScript(parsed));
            for( var parsed : analysed ) {
                store(parsed);
                built.add(parsed.entry);
            }

            var previous = commit(analysed, removed);
            var result = new TreeSet<URI>(removed);
            result.addAll(project.collectGarbage(previous));
            return new Result(built, result);
        }

        // -- unchanged files

        /**
         * Keep the last build of each entry whose text is the same as
         * in its last build, when nothing else changed, so that it
         * keeps its stamp and its dependents stay fresh. This happens
         * when a file is opened or closed without changes.
         *
         * @param initial
         * @return the kept entries
         */
        private List<FileEntry> keepUnchanged(Collection<FileEntry> initial) {
            var documents = workspace.engine().documents();
            var pool = workspace.engine().environment().readPool();
            var files = workspace.engine().environment().files();
            var candidates = new ArrayList<FileEntry>();
            var reads = new ArrayList<Future<Read>>();
            for( var entry : initial ) {
                if( project.entry(entry.uri) != entry || entry.builtInputVersion == entry.inputVersion )
                    continue;
                if( entry.otherInputChanged || entry.builtText == null || entry.internalError != null )
                    continue;
                // without file watchers, an include target may have been
                // created or deleted since the last build
                var closed = new ArrayList<Path>();
                var present = new ArrayList<Boolean>();
                var openChanged = false;
                for( var dep : entry.depStamps.entrySet() ) {
                    var wasPresent = dep.getValue() != FileEntry.MISSING;
                    if( documents.isOpen(dep.getKey()) ) {
                        openChanged |= !wasPresent;
                    }
                    else {
                        closed.add(Path.of(dep.getKey()));
                        present.add(wasPresent);
                    }
                }
                if( openChanged )
                    continue;
                var document = documents.get(entry.uri).map(DocumentStore.OpenDocument::text);
                var path = entry.path;
                candidates.add(entry);
                reads.add(submit(pool, () -> {
                    for( int i = 0; i < closed.size(); i++ ) {
                        if( files.exists(closed.get(i)) != present.get(i) )
                            return new Read(document.orElse(null), false);
                    }
                    return new Read(document.isPresent() ? document.get() : files.readText(path), true);
                }));
            }
            var result = new ArrayList<FileEntry>();
            // dependencies come first, so that their dependents can be kept too
            for( int i = 0; i < candidates.size(); i++ ) {
                var entry = candidates.get(i);
                Read read;
                try {
                    read = reads.get(i).get();
                }
                catch( InterruptedException e ) {
                    Thread.currentThread().interrupt();
                    continue;
                }
                catch( ExecutionException e ) {
                    if( e.getCause() instanceof VirtualMachineError vme )
                        throw vme;
                    // reported by the build
                    continue;
                }
                if( read.text() == null )
                    continue;
                if( !read.sameTargets() || !read.text().equals(entry.builtText) || !isOtherwiseFresh(entry) ) {
                    texts.put(entry.uri, read.text());
                    continue;
                }
                entry.builtInputVersion = entry.inputVersion;
                entry.builtFromVersion = documents.get(entry.uri).map(DocumentStore.OpenDocument::version).orElse(null);
                result.add(entry);
            }
            return result;
        }

        /**
         * The current text of a file, and whether each of its include
         * targets exists if and only if it existed in the last build.
         */
        private record Read(String text, boolean sameTargets) {}

        /**
         * Whether every dependency of an entry is unchanged since its
         * last build.
         */
        private boolean isOtherwiseFresh(FileEntry entry) {
            for( var dep : entry.depStamps.entrySet() ) {
                if( project.stampOf(dep.getKey()) != dep.getValue() )
                    return false;
                var target = project.entry(dep.getKey());
                if( target != null && !project.isFresh(target) )
                    return false;
            }
            return true;
        }

        // -- parse

        private List<Parsed> parseAll(List<FileEntry> entries) {
            var documents = workspace.engine().documents();
            var pool = workspace.engine().environment().readPool();
            var tasks = new ArrayList<Parsed>(entries.size());
            var futures = new ArrayList<Future<?>>(entries.size());
            for( var entry : entries ) {
                var document = documents.get(entry.uri);
                var parsed = new Parsed(entry, entry.inputVersion, document.map(DocumentStore.OpenDocument::version).orElse(null));
                var text = document.map(DocumentStore.OpenDocument::text).or(() -> Optional.ofNullable(texts.get(entry.uri)));
                Callable<Void> task = () -> {
                    read(parsed, text);
                    if( parsed.text != null )
                        parse(parsed);
                    if( parsed.module != null )
                        readSchema(parsed);
                    return null;
                };
                tasks.add(parsed);
                futures.add(submit(pool, task));
            }
            for( int i = 0; i < futures.size(); i++ ) {
                try {
                    futures.get(i).get();
                }
                catch( InterruptedException e ) {
                    Thread.currentThread().interrupt();
                    tasks.get(i).internalError = e;
                }
                catch( ExecutionException e ) {
                    if( e.getCause() instanceof VirtualMachineError vme )
                        throw vme;
                    tasks.get(i).internalError = e.getCause();
                }
            }
            for( var parsed : tasks ) {
                if( parsed.internalError != null )
                    logInternalError(parsed, "parsing", parsed.internalError);
                if( parsed.readError != null )
                    workspace.engine().log(MessageType.Warning, "Failed to read " + parsed.entry.path + " -- " + parsed.readError);
            }
            return tasks;
        }

        private <T> Future<T> submit(ExecutorService pool, Callable<T> task) {
            try {
                return pool.submit(task);
            }
            catch( RejectedExecutionException e ) {
                // the pool is shut down -- run on this thread
                var inline = new FutureTask<>(task);
                inline.run();
                return inline;
            }
        }

        /**
         * Read a file. Runs on the read pool, so it must not touch
         * any shared state.
         */
        private void read(Parsed parsed, Optional<String> document) {
            var entry = parsed.entry;
            String text;
            if( document.isPresent() ) {
                text = document.get();
            }
            else {
                try {
                    text = workspace.engine().environment().files().readText(entry.path);
                }
                catch( NoSuchFileException e ) {
                    parsed.missing = true;
                    return;
                }
                catch( IOException e ) {
                    // treated as missing, and retried on the next event
                    parsed.readError = e;
                    parsed.missing = true;
                    return;
                }
            }
            parsed.text = text;
        }

        /**
         * Read the parameter schema next to a script, if the script has
         * an entry workflow without a params block, also while the script
         * is malformed (for completion of `params.`). Runs on the read
         * pool, so it must not touch any shared state. A schema that
         * cannot be read is ignored, as if it did not exist.
         */
        private void readSchema(Parsed parsed) {
            if( ParameterSchemaVisitor.entryWorkflow(parsed.module) == null )
                return;
            var files = workspace.engine().environment().files();
            var path = parsed.entry.path.getParent().resolve(ParameterSchema.FILE_NAME);
            if( !files.exists(path) )
                return;
            String text;
            try {
                text = files.readText(path);
            }
            catch( IOException e ) {
                return;
            }
            parsed.schema = ParameterSchema.parse(text);
        }

        /**
         * Parse a file. Runs on the read pool, so it must not touch
         * any shared state. An exception is reported by the caller as
         * an internal error.
         */
        private static void parse(Parsed parsed) {
            var path = parsed.entry.path;
            if( parsed.entry.kind == FileKind.SCRIPT ) {
                parsed.module = Module.parse(path, parsed.text);
                parsed.diagnostics = parseDiagnostics(parsed.module.parse(), true);
            }
            else {
                parsed.config = ConfigModule.parse(path, parsed.text);
                parsed.diagnostics = parseDiagnostics(parsed.config.parse(), false);
            }
        }

        /**
         * The diagnostics of the parser, as nf-lang reports them: only
         * the syntax errors of a script that is not well-formed.
         *
         * @param parse
         * @param syntaxOnlyIfMalformed
         */
        private static List<EntryDiagnostic> parseDiagnostics(ParseResult<?> parse, boolean syntaxOnlyIfMalformed) {
            var wellFormed = parse.wellFormed();
            var result = new ArrayList<EntryDiagnostic>();
            for( var d : parse.diagnostics() ) {
                var syntax = parse.isSyntaxError(d);
                if( wellFormed || syntax || !syntaxOnlyIfMalformed )
                    result.add(EntryDiagnostic.of(d, syntax));
            }
            return result;
        }

        // -- discover

        private void discover(Parsed parsed, List<FileEntry> next) {
            contained(parsed, "resolving dependencies of", () -> {
                if( parsed.entry.kind == FileKind.SCRIPT )
                    discoverScript(parsed);
                else
                    discoverConfig(parsed);
            });
            for( var target : parsed.targets ) {
                var entry = project.entry(target);
                if( entry == null )
                    entry = project.getOrCreate(target, roleFor(Path.of(target)));
                if( entry == null || batch.containsKey(target) )
                    continue;
                // a stale target is a member of its own stale closure
                for( var component : project.staleClosure(List.of(entry)) ) {
                    for( var stale : component ) {
                        if( !batch.containsKey(stale.uri) ) {
                            batch.put(stale.uri, null);
                            next.add(stale);
                        }
                    }
                }
            }
            // an entry whose file no longer exists is removed by the build
            for( var candidate : parsed.candidates ) {
                var entry = project.entry(candidate);
                if( entry != null && !parsed.targets.contains(candidate) && !batch.containsKey(candidate) ) {
                    batch.put(candidate, null);
                    next.add(entry);
                }
            }
        }

        private FileEntry.Role roleFor(Path path) {
            return project.contains(path) && !project.isExcluded(path)
                ? FileEntry.Role.WORKSPACE
                : FileEntry.Role.DEPENDENCY;
        }

        private void discoverScript(Parsed parsed) {
            for( var decl : parsed.module.root().decls() ) {
                if( !(decl instanceof Decl.Include include) || include.source() == null )
                    continue;
                var source = include.source().value();
                if( source == null )
                    continue;
                if( source.startsWith("plugin/") ) {
                    parsed.hasPluginInclude = true;
                    continue;
                }
                for( var candidate : includeCandidates(parsed.entry.uri, source) )
                    addTarget(parsed, candidate);
            }
            if( parsed.hasPluginInclude ) {
                for( var config : governingConfigs(parsed.entry.path) )
                    addTarget(parsed, config.toUri());
            }
        }

        /**
         * Get the paths that an include could resolve to: its current
         * target, and the main script of the module directory, which
         * takes precedence once it exists.
         *
         * @param uri
         * @param source
         */
        private List<URI> includeCandidates(URI uri, String source) {
            var result = new ArrayList<URI>(2);
            try {
                result.add(IncludePaths.getIncludeUri(uri, source, project.root));
            }
            catch( Exception e ) {
                // reported by include resolution
            }
            var module = moduleDir(uri, source);
            if( module != null )
                result.add(module.resolve("main.nf").normalize().toUri());
            return result;
        }

        /**
         * Get the module directory of an include, following
         * {@link IncludePaths} and the fallback remote module resolver.
         */
        private Path moduleDir(URI uri, String source) {
            var path = Path.of(uri);
            if( IncludePaths.isLocalModule(source) )
                return path.getParent().resolve(source);
            var base = RemoteModuleResolver.resolveBaseDir(path, project.root);
            if( base == null )
                return null;
            var modules = base.resolve(RemoteModuleResolver.MODULES_DIR).normalize();
            var result = modules.resolve(source).normalize();
            return result.startsWith(modules) ? result : null;
        }

        private void discoverConfig(Parsed parsed) {
            var sources = new ArrayList<String>();
            configIncludes(parsed.config.root().stmts(), sources);
            for( var source : sources ) {
                URI target;
                try {
                    target = ConfigResolver.includeUri(parsed.entry.uri, source);
                }
                catch( Exception e ) {
                    // reported by the config resolver
                    continue;
                }
                addTarget(parsed, target);
            }
        }

        /**
         * Collect the sources of the includes that are given as string
         * literals, at any depth.
         */
        private static void configIncludes(List<ConfigStmt> stmts, List<String> result) {
            for( var stmt : stmts ) {
                if( stmt instanceof ConfigStmt.Include include ) {
                    var path = include.path();
                    while( path instanceof Expr.Paren paren )
                        path = paren.expr();
                    if( path instanceof Expr.StrLit lit && lit.value() != null )
                        result.add(lit.value());
                }
                else if( stmt instanceof ConfigStmt.Scope scope ) {
                    configIncludes(scope.body(), result);
                }
                else if( stmt instanceof ConfigStmt.Selector selector ) {
                    configIncludes(selector.body(), result);
                }
            }
        }

        private void addTarget(Parsed parsed, URI target) {
            var canonical = Uris.canonical(target);
            if( canonical.isEmpty() || canonical.get().equals(parsed.entry.uri) )
                return;
            var path = Path.of(canonical.get());
            if( !FileKind.isManaged(path) )
                return;
            parsed.candidates.add(canonical.get());
            if( isPresent(canonical.get()) )
                parsed.targets.add(canonical.get());
        }

        private boolean isPresent(URI uri) {
            return workspace.engine().documents().isOpen(uri) || workspace.engine().environment().files().exists(Path.of(uri));
        }

        /**
         * Get the `nextflow.config` files that may declare the plugins
         * of a script: one in each ancestor directory of the script, up
         * to the project root. In the default project, only open or
         * already loaded config files are considered.
         */
        private List<Path> governingConfigs(Path script) {
            var result = new ArrayList<Path>();
            for( var dir = script.getParent(); dir != null; dir = dir.getParent() ) {
                if( project.root != null && !dir.startsWith(project.root) )
                    break;
                var config = dir.resolve(MAIN_CONFIG);
                var uri = config.toUri();
                if( project.root != null || project.entry(uri) != null || workspace.engine().documents().isOpen(uri) )
                    result.add(config);
                if( dir.equals(project.root) )
                    break;
            }
            return result;
        }

        private List<Parsed> postOrder() {
            var components = DependencyGraph.components(batch.keySet().stream().sorted().toList(), (uri) -> {
                var parsed = batch.get(uri);
                return parsed != null ? parsed.targets.stream().filter(batch::containsKey).toList() : List.of();
            });
            var result = new ArrayList<Parsed>(batch.size());
            for( var component : components ) {
                for( var uri : component )
                    result.add(batch.get(uri));
            }
            return result;
        }

        // -- analysis

        private void analyseConfig(Parsed parsed) {
            var config = parsed.config;
            var resolution = new ConfigResolver(STDLIB, configLoader(), config).resolve();
            parsed.resolution = resolution;
            var diagnostics = new ArrayList<>(parsed.diagnostics);
            if( config.isWellFormed() ) {
                for( var d : resolution.diagnostics() )
                    diagnostics.add(EntryDiagnostic.of(d, false));
                diagnostics.sort(Comparator.comparingInt(d -> d.span().start()));
            }
            var specs = new ConfigSpecVisitor(config, resolution, new ConfigSpecVisitor.PluginLookup() {
                @Override
                public PluginSpec get(PluginRef ref) {
                    var lookup = workspace.plugins().lookup(ref);
                    parsed.pluginLookups.add(ref);
                    return lookup.spec().orElse(null);
                }

                @Override
                public boolean isPending(PluginRef ref) {
                    return workspace.plugins().lookup(ref).pending();
                }
            });
            // a malformed config reports only syntax errors, but its spec and plugins are still used
            var specDiagnostics = specs.visit();
            if( config.isWellFormed() )
                diagnostics.addAll(specDiagnostics);
            parsed.diagnostics = diagnostics;
            parsed.pluginRefs.addAll(specs.getPluginRefs());
            parsed.spec = specs.getSpec();
            parsed.params = specs.getParams();
        }

        /**
         * The loader with which a config file checks that its includes
         * exist. An open document counts as present, as for scripts.
         */
        private SourceLoader configLoader() {
            return new SourceLoader() {
                @Override
                public String read(Path path) {
                    return null;
                }

                @Override
                public boolean exists(Path path) {
                    return isPresent(path.toUri());
                }
            };
        }

        /**
         * Analyse the scripts of the batch with one nf-lang analysis.
         * The analysis fails as a whole if it fails for one script, in
         * which case the scripts are analysed again on their own,
         * dependents first, so that only the scripts whose analysis
         * fails get an internal error. A script in the closure of a
         * successful analysis takes its results from it, so that the
         * scripts included by a successful dependent are not analysed
         * again.
         *
         * @param scripts the analysable scripts of the batch, in post-order
         */
        private void analyseScripts(List<Parsed> scripts) {
            if( scripts.isEmpty() )
                return;
            var lib = libIndex();
            Analysis analysis;
            try {
                analysis = analyse(scripts, lib);
            }
            catch( VirtualMachineError e ) {
                throw e;
            }
            catch( Throwable e ) {
                if( scripts.size() == 1 ) {
                    scripts.get(0).internalError = e;
                    logInternalError(scripts.get(0), "analysing", e);
                    return;
                }
                workspace.engine().log(MessageType.Warning, "Failed to analyse a batch of " + scripts.size() + " scripts, analysing each script on its own -- " + e);
                var collected = new LinkedHashSet<Parsed>();
                for( int i = scripts.size() - 1; i >= 0; i-- ) {
                    var parsed = scripts.get(i);
                    if( collected.contains(parsed) )
                        continue;
                    contained(parsed, "analysing", () -> {
                        var single = analyse(List.of(parsed), lib);
                        for( var other : scripts ) {
                            if( !collected.contains(other) && single.modules().get(other.entry.uri) == other.module ) {
                                collected.add(other);
                                contained(other, "analysing", () -> collect(single.analysis(), other));
                            }
                        }
                        adopt(single);
                    });
                }
                return;
            }
            for( var parsed : scripts )
                contained(parsed, "analysing", () -> collect(analysis.analysis(), parsed));
            adopt(analysis);
        }

        /**
         * An analysis, with the scripts that it was given by path.
         */
        private record Analysis(ScriptAnalysis analysis, Map<URI, Module> modules) {}

        /**
         * Analyse the given scripts with the scripts that they include,
         * transitively, which are the parsed scripts of the batch, or
         * else the built scripts of the project.
         */
        private Analysis analyse(List<Parsed> scripts, LibIndex lib) {
            var modules = new LinkedHashMap<URI, Module>();
            var queue = new ArrayDeque<URI>();
            for( var parsed : scripts ) {
                modules.put(parsed.entry.uri, parsed.module);
                queue.add(parsed.entry.uri);
            }
            while( !queue.isEmpty() ) {
                for( var target : includeCandidates(queue.remove()) ) {
                    if( modules.containsKey(target) )
                        continue;
                    var module = builtModule(target);
                    if( module != null ) {
                        modules.put(target, module);
                        queue.add(target);
                    }
                }
            }
            modules.values().forEach(beforeAnalysis);
            var result = new ScriptAnalysis(STDLIB, NO_SOURCES, project.root, lib, pluginFunctions());
            result.add(modules.values());
            for( var e : modules.entrySet() ) {
                var schema = schemaOf(e.getKey());
                if( schema != null && schema.paramsType() != null )
                    result.declareParams(e.getValue(), schema.paramsType());
            }
            result.analyze();
            return new Analysis(result, modules);
        }

        /**
         * Get the parameter schema that applies to a script of the batch,
         * or else to a built script, or null.
         */
        private ParameterSchema schemaOf(URI uri) {
            if( batch.containsKey(uri) ) {
                var parsed = batch.get(uri);
                return parsed != null ? parsed.schema : null;
            }
            var entry = project.entry(uri);
            return entry != null ? entry.schema : null;
        }

        /**
         * The functions of the plugins that a script includes, from the
         * plugins of its governing config file. The specs that the
         * scripts of the batch look up are recorded, so that they are
         * rebuilt when a spec is fetched; the included scripts from
         * outside of the batch looked them up in their last build.
         */
        private PluginFunctions pluginFunctions() {
            if( batchModules == null ) {
                batchModules = new IdentityHashMap<>();
                for( var parsed : batch.values() ) {
                    if( parsed != null && parsed.module != null )
                        batchModules.put(parsed.module, parsed);
                }
            }
            return (includer, pluginId, name) -> {
                var parsed = batchModules.get(includer);
                var path = parsed != null ? parsed.entry.path : includer.path();
                var ref = governingPluginRef(path, pluginId);
                if( ref == null )
                    return List.<MethodDecl>of();
                var lookup = workspace.plugins().lookup(ref);
                if( parsed != null )
                    parsed.pluginLookups.add(ref);
                return lookup.spec()
                    .map(spec -> ResolvePluginIncludeVisitor.functions(spec, name))
                    .orElse(List.of());
            };
        }

        /**
         * Let the included scripts from outside of the batch, which
         * are fresh, take their results from a new analysis, which
         * are the same as those of their last build, so that a project
         * retains about one analysis of each script rather than every
         * analysis that a script was given to.
         */
        private void adopt(Analysis analysis) {
            for( var e : analysis.modules().entrySet() ) {
                if( batch.containsKey(e.getKey()) )
                    continue;
                var entry = project.entry(e.getKey());
                var module = e.getValue();
                if( entry == null || entry.module != module || entry.internalError != null || entry.analysis == analysis.analysis() )
                    continue;
                try {
                    var resolution = analysis.analysis().resolution(module);
                    var typing = analysis.analysis().typing(module);
                    entry.analysis = analysis.analysis();
                    entry.resolution = resolution;
                    entry.typing = typing;
                }
                catch( VirtualMachineError ex ) {
                    throw ex;
                }
                catch( Throwable ex ) {
                    // keeps the results of its last build
                }
            }
        }

        /**
         * Get the paths that the includes of a script of the batch, or
         * of a built script, could resolve to.
         */
        private Collection<URI> includeCandidates(URI uri) {
            if( batch.containsKey(uri) ) {
                var parsed = batch.get(uri);
                return parsed != null ? parsed.candidates : List.of();
            }
            var entry = project.entry(uri);
            return entry != null ? entry.depStamps.keySet() : List.of();
        }

        /**
         * Get the parsed script of a path: the one of the batch, or else
         * the last build of its entry, or null. A script whose analysis
         * failed is given too, as from outside of the batch, so that the
         * analysis of its includers fails rather than reports a missing
         * include.
         */
        private Module builtModule(URI uri) {
            if( batch.containsKey(uri) ) {
                var parsed = batch.get(uri);
                return parsed != null ? parsed.module : null;
            }
            var entry = project.entry(uri);
            return entry != null ? entry.module : null;
        }

        /**
         * Get the index of the classes in `lib/`, which is read on the
         * read pool when it is missing.
         */
        private LibIndex libIndex() {
            if( project.libIndex != null )
                return project.libIndex;
            var root = project.root;
            var pool = workspace.engine().environment().readPool();
            try {
                project.libIndex = submit(pool, () -> LibIndex.of(root)).get();
            }
            catch( InterruptedException e ) {
                Thread.currentThread().interrupt();
                return LibIndex.EMPTY;
            }
            catch( ExecutionException e ) {
                if( e.getCause() instanceof VirtualMachineError vme )
                    throw vme;
                workspace.engine().log(MessageType.Warning, "Failed to index the lib directory of " + root + " -- " + e.getCause());
                project.libIndex = LibIndex.EMPTY;
            }
            return project.libIndex;
        }

        /**
         * Collect the results of the analysis of a script.
         */
        private static void collect(ScriptAnalysis analysis, Parsed parsed) {
            var module = parsed.module;
            parsed.analysis = analysis;
            parsed.resolution = analysis.resolution(module);
            parsed.typing = analysis.typing(module);
            var diagnostics = new ArrayList<>(parsed.diagnostics);
            for( var d : analysis.analysisDiagnostics(module) )
                diagnostics.add(EntryDiagnostic.of(d, false));
            diagnostics.sort(Comparator.comparingInt(d -> d.span().start()));
            parsed.diagnostics = diagnostics;
        }

        /**
         * Run the checks of the language server on a well-formed script:
         * plugin includes and the parameter schema.
         */
        private void checkScript(Parsed parsed) {
            if( !parsed.module.isWellFormed() )
                return;
            var diagnostics = new ArrayList<>(parsed.diagnostics);
            if( parsed.hasPluginInclude )
                diagnostics.addAll(checkPluginIncludes(parsed));
            diagnostics.addAll(new ParameterSchemaVisitor(parsed.module, parsed.resolution, parsed.schema).visit());
            diagnostics.sort(Comparator.comparingInt(d -> d.span().start()));
            parsed.diagnostics = diagnostics;
        }

        private List<EntryDiagnostic> checkPluginIncludes(Parsed parsed) {
            return new ResolvePluginIncludeVisitor(parsed.module, new ResolvePluginIncludeVisitor.PluginResolver() {
                @Override
                public PluginSpec get(String name) {
                    var lookup = lookup(name);
                    return lookup != null ? lookup.spec().orElse(null) : null;
                }

                @Override
                public boolean isPending(String name) {
                    var lookup = lookup(name);
                    return lookup != null && lookup.pending();
                }

                private PluginSpecs.Lookup lookup(String name) {
                    var ref = governingPluginRef(parsed.entry.path, name);
                    if( ref == null )
                        return null;
                    var lookup = workspace.plugins().lookup(ref);
                    parsed.pluginLookups.add(ref);
                    return lookup;
                }
            }).visit();
        }

        /**
         * Get the release of a plugin that the governing config file of
         * a script declares, or null.
         */
        private PluginRef governingPluginRef(Path script, String name) {
            for( var ref : governingPluginRefs(script) ) {
                if( ref.name().equals(name) )
                    return ref;
            }
            return null;
        }

        /**
         * Get the plugins declared by the nearest governing config file
         * that declares any.
         */
        private List<PluginRef> governingPluginRefs(Path script) {
            for( var config : governingConfigs(script) ) {
                var uri = config.toUri();
                var parsed = batch.get(uri);
                if( parsed != null ) {
                    if( !parsed.pluginRefs.isEmpty() )
                        return parsed.pluginRefs;
                    continue;
                }
                var entry = project.entry(uri);
                if( entry != null && !entry.pluginRefs.isEmpty() )
                    return entry.pluginRefs;
            }
            return List.of();
        }

        private void contained(Parsed parsed, String step, Runnable action) {
            if( !parsed.isAnalysable() )
                return;
            try {
                action.run();
            }
            catch( VirtualMachineError e ) {
                throw e;
            }
            catch( Throwable e ) {
                parsed.internalError = e;
                logInternalError(parsed, step, e);
            }
        }

        // -- store and commit

        private void store(Parsed parsed) {
            var entry = parsed.entry;
            workspace.parses.merge(entry.uri, 1, Integer::sum);
            entry.releaseAst();
            entry.module = parsed.module;
            entry.config = parsed.config;
            entry.builtText = parsed.hasAst() ? parsed.text : null;
            entry.diagnostics = List.copyOf(parsed.diagnostics);
            entry.schema = parsed.schema;
            entry.spec = parsed.spec;
            entry.params = parsed.params;
            if( parsed.internalError == null ) {
                entry.analysis = parsed.analysis;
                entry.resolution = parsed.resolution;
                entry.typing = parsed.typing;
            }
            entry.internalError = parsed.internalError;
        }

        /**
         * Record the results of the build in the project.
         *
         * @return the previous dependencies of the built and removed
         *         entries, which may now be unreachable
         */
        private Set<URI> commit(List<Parsed> analysed, Set<URI> removed) {
            // stamps first, so that dependencies in the batch carry their new stamps
            for( var parsed : analysed )
                parsed.entry.stamp = workspace.nextSeq();
            var previous = new TreeSet<URI>();
            for( var uri : removed ) {
                var entry = project.entry(uri);
                if( entry == null )
                    continue;
                previous.addAll(entry.depStamps.keySet());
                project.remove(entry);
            }
            for( var parsed : analysed ) {
                var entry = parsed.entry;
                var depStamps = new TreeMap<URI, Long>();
                for( var candidate : parsed.candidates )
                    depStamps.put(candidate, project.stampOf(candidate));
                previous.addAll(entry.depStamps.keySet());
                project.graph.setEdges(entry.uri, entry.depStamps.keySet(), depStamps.keySet());
                entry.depStamps = depStamps;
                entry.builtInputVersion = parsed.inputVersion;
                entry.builtFromVersion = parsed.documentVersion;
                entry.otherInputChanged = false;
                entry.pluginRefs = List.copyOf(parsed.pluginRefs);
                entry.pluginLookups = Set.copyOf(parsed.pluginLookups);
            }
            return previous;
        }

        private void logInternalError(Parsed parsed, String step, Throwable e) {
            workspace.engine().logError("Internal error while " + step + " " + parsed.entry.uri.getPath(), e);
        }
    }

}
