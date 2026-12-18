# Internals

How the language server is organized, for contributors: the packages, the threads, the path of a message from the client to a response, and the rules that the engine relies on. Terms are defined in the [glossary](../GLOSSARY.md). The design decision behind the engine is in [ADR 20261023](adr/20261023-language-service-core.md).

## Modules and packages

```text
nextflow.lsp/
├── NextflowLanguageServer     # lsp4j adapter: each notification → Event, each request → RequestSpec + body
├── ClientUris                 # client URI ↔ canonical URI, at the boundary of requests and responses
├── AotTraining                # training workload for the AOT cache, run by the bundle launcher
├── engine/                    # the single-threaded core; everything is engine-confined unless noted
│   ├── Engine                 # mailbox, request dispatch, parking, background scheduling
│   ├── SerialExecutor         # one logical thread with timers; ThreadSerialExecutor ("nextflow-engine")
│   ├── EngineEnvironment      # threads, clock, FileAccess, registry client, exiter; DefaultEngineEnvironment
│   ├── EngineState            # what the engine drives; implemented by Workspace
│   ├── Event, RequestSpec, Need, RequestContext   # engine inputs and what a request body sees
│   ├── DocumentStore          # open documents
│   ├── Workspace              # folders + default project, routing, event handling, slices, progress
│   ├── WorkspaceRoute         # builds what a request needs, creates its context
│   ├── Project                # entries of one workspace folder, its lib/ index, freshness queries
│   ├── FileEntry              # build state of one file
│   ├── DependencyGraph        # reverse dependency index; transitive dependents; strongly connected components
│   ├── Builder                # rebuilds a dependency-closed batch from text
│   ├── DiagnosticsLedger      # last published diagnostics per URI; publishes only differences
│   ├── IndexProgress          # work-done progress "Indexing"
│   ├── PluginSpecs            # per-registry cache of plugin specs; PluginRegistryClient, LocalPluginRegistryClient, HttpPluginRegistryClient
│   ├── ProjectHandle          # ProjectView of a request; ScriptEntryView, ConfigEntryView
│   └── FileKind, FileAccess, Uris, Settings   # file kinds, injectable I/O, canonical URIs, settings parsing
├── ast/                       # read-only views for providers (ProjectView, AstView, ScriptView, ConfigView), Located, EntryDiagnostic;
│                              # Definitions (what a node refers to), References, Labels (hover labels and doc comments),
│                              # CompletionHelper (completion items of scopes and types)
├── services/                  # provider interfaces, LanguageServerConfiguration, ErrorReportingMode
│   ├── script/                # Script*Provider, preview providers, and the script analysis visitors that Builder runs
│   │   └── dag/               # DataflowVisitor → Graph → MermaidRenderer, for the DAG preview
│   └── config/                # Config*Provider, and the config analysis visitors that Builder runs
├── spec/                      # PluginRef, PluginSpec, ParameterSchema; ConfigSpecFactory, ScriptSpecFactory (JSON with Gson)
└── util/                      # JsonUtils, LanguageServerUtils (offsets ↔ LSP positions), Logger, Positions
```

The runtime classpath (the shadow jar) is the server, nf-lang (with pf4j, slf4j-api and java-semver), lsp4j and Gson. It has no Groovy (`GroovyFreeTest`): nf-lang parses and analyses without it, and JSON is read with Gson.

Outside `src/main`: `src/spec` holds `SpecWriter`, which the `buildSpec` task runs to generate the core `definitions.json`. It is the only Groovy code, compiled with the `groovyCompiler` configuration and run on the Nextflow runtime (`nextflowRuntime`) at build time. `gradle/bundle.gradle` builds the standalone bundle per platform: a `jlink` runtime of the JDK modules that `jdeps` finds in the shadow jar plus `java.se`, and the launcher `src/bundle/nextflow-lsp`, which trains the AOT cache by running `AotTraining` on a copy of nf-core/methylseq that the build clones. nf-lang resolves the JDK classes that scripts name (`java.time.LocalDate`) by reflection through the platform class loader, and reports a `java.*` name that it does not find as undefined, so the image has every Java SE module, as the Nextflow runtime does (the native libraries of `java.desktop` are left out, since its classes are only reflected). Classes of JDK-specific modules (`com.sun.*`, `jdk.*`) are not in the image and have the unknown type, without an error.

## Threads

| Thread | Runs | Must not |
|---|---|---|
| lsp4j reader | `NextflowLanguageServer` handlers: canonicalize the URI, `Engine.submit` or `Engine.request`, return. Also the callbacks of client requests. | touch engine state, block, or do I/O |
| `nextflow-engine` | every mailbox task and timer: events, requests, background slices, analysis, provider bodies, publishing diagnostics | wait on anything but its own read-pool futures |
| read pool (`ForkJoinPool`, `cores − 1` clamped to 1–4) | `Builder` file reads, parsing (`Module.parse`, `ConfigModule.parse`), parameter schemas, and the `lib/` index | touch engine state, analyse |
| `nextflow-io-N` (4) | directory walks | touch engine state; it returns an `Event` |
| `nextflow-fetch-N` (2) | plugin spec fetches (installed plugins, then registry) | touch engine state; it returns an `Event` |

Request futures are completed on the engine thread, and lsp4j writes the responses. Tests replace every thread, the clock, the file system and the registry through `EngineEnvironment`.

## From message to response

```mermaid
flowchart TB
    C[client] -->|notification / request| R[lsp4j reader<br/>NextflowLanguageServer]
    R -->|Event, RequestSpec| Q[engine mailbox<br/>Engine, SerialExecutor]
    Q -->|Event| EV[Workspace.apply<br/>DocumentStore]
    EV -->|bump input versions| P[Project<br/>FileEntry, DependencyGraph]
    EV -->|schedule| BG[background slice<br/>Workspace.runSlice]
    Q -->|request| RQ[WorkspaceRoute<br/>route, prepare, body]
    RQ -.->|project not indexed| PK[parked requests]
    BG -->|resume| PK
    BG --> B[Builder<br/>read, parse, analyse, commit]
    RQ -->|prepare| B
    B --> P
    B --> L[DiagnosticsLedger]
    L -->|publishDiagnostics| C
    RQ -->|ProjectHandle| PR[providers<br/>ScriptView / ConfigView]
    PR -->|response| C
    IO[io pool: walk] -->|Event| Q
    F[fetch pool: registry] -->|Event| Q
    RP[read pool] -->|parsed files| B
```

Events only bump input versions; nothing is built when an event is applied. Files are built by requests, for what they need, and by background slices: immediately while a project is indexing or requests are parked, and after the debounce (`Engine.DEFAULT_DEBOUNCE`) otherwise.

## Notifications

```text
NextflowLanguageServer.didChange          # reader thread: Engine.submit(Event), return
Engine                                    # engine thread
  DocumentStore                           # apply the change to the open document
  Workspace.apply                         # bump the file, schedule a background slice, update progress
Engine (after the debounce)
  Workspace.runSlice                      # build a slice of the stale entries, open files first
    Builder → DiagnosticsLedger
  resume parked requests; schedule another slice if work remains
```

See `Workspace` for how each event is handled:

- `didOpen` adds the file to the project it routes to, even if excluded, and bumps it and its includers, since the file may be new.
- `didClose` bumps the file and its includers, and releases the entry if it is in the default project or excluded, unless another file still includes it. If the text is unchanged, the build keeps the entry's last build, so its dependents stay fresh.
- `didChangeWatchedFiles` bumps what the change can affect: every script of the project for a change under `lib/`, the scripts of the directory for `nextflow_schema.json`, the file and its includers for a managed file that is not open. A deleted directory bumps the entries under it and re-walks their folders, unless it is excluded, in which case only the files that include from it are bumped.
- `didChangeConfiguration` applies the settings with `Settings` (an invalid value keeps the current one and warns), replaces `PluginSpecs` for a new registry URL, re-walks every folder for new exclude patterns, and republishes diagnostics if needed. The server does not pull `workspace/configuration`.
- `initialize` creates a `Project` per workspace folder; `initialized` registers the file watchers, if the client supports dynamic registration, and walks each folder. `didChangeWorkspaceFolders` removes the projects of removed folders, moving their open files to their new owner, and adds and walks a project per added folder.
- `didSave`, `didCreateFiles`, `didDeleteFiles` and `didRenameFiles` are only logged.

## Requests

```text
NextflowLanguageServer.hover              # reader thread: canonicalize, Engine.request(RequestSpec, emptyValue, body)
Engine                                    # engine thread
  Workspace.route → WorkspaceRoute        # no project serves the URI → emptyValue
    not indexed and the need requires it → park, retry after each slice
  WorkspaceRoute.prepare                  # build what the need covers
  WorkspaceRoute.context → RequestContext
  body → provider with a ScriptView or ConfigView → result
```

`Need.PROJECT` is used by references, rename, incoming calls and `previewWorkspace`; `Need.ALL` by `workspace/symbol`; `Need.PROJECT_CONFIGS` by `previewConfig`; everything else is `Need.FILE`. A position-based request whose document changed while it was parked fails with `ContentModified`. A cancelled request is dropped from the parked list, and its `CancelChecker` stops build loops and the providers that take one. Shutdown fails parked and later requests with `InvalidRequest`. A background slice that throws is retried once after the debounce; a second failure fails the parked requests with `InternalError`. See `Engine` for the exact sequence.

## Builds

`Builder.build` rebuilds every entry of a batch from its current text, in these stages:

1. **Keep unchanged**: an entry whose text, include targets and other inputs are unchanged keeps its last build.
2. **Read and parse** each file with nf-lang (on the read pool), and discover its includes from the AST, also of a file with syntax errors; the stale closure of each include target joins the batch, until the batch is closed. A script with an entry workflow and no params block also reads the `nextflow_schema.json` next to it (`ParameterSchema`, strict JSON), also while it has syntax errors.
3. **Analyse** the batch: each config file on its own (`ConfigResolver`, then `ConfigSpecVisitor`, which checks the settings against the config spec with the scopes of the declared plugins, and their values with nf-lang's `ConfigTypes`, in file order so that `params` are typed by the params assigned above; a config file with syntax errors reports only those, but still yields its spec and plugins), then the scripts of the batch together, with one new nf-lang `ScriptAnalysis` that is also given the scripts they include from outside the batch (fresh, as last built), transitively. The analysis is given the plugin functions (`PluginFunctions`, from the plugins of each includer's governing config) and the params of each script's parameter schema (`ScriptAnalysis.declareParams`), so that typed scripts check plugin calls and params. The names of a script with syntax errors are resolved as far as possible; only its syntax errors are reported. Then the checks of the language server on well-formed scripts (`ResolvePluginIncludeVisitor`: unknown plugins and names, as warnings; `ParameterSchemaVisitor`: params of the entry workflow that the schema does not declare).
4. **Store** the parsed file, its diagnostics and the analysis results (`Resolution`, `Typing`, and the analysis for on-demand queries; the config spec of a config file and the parameter schema of a script) on the entry. The included scripts from outside the batch take their results from the new analysis too (they are the same as from their last build), so that the project keeps about one analysis per script instead of every analysis that a script was given to. Node parents are computed on first use.
5. **Commit** new stamps and dependency edges, then collect dependency-only entries that no workspace entry reaches any more.

- **Dependency edges.** A script depends on every path its includes could resolve to, and, if it has a `plugin/` include, on its governing configs: the `nextflow.config` of each ancestor directory up to the project root (in the default project, only those that are open or already loaded). It uses the plugins of the nearest one that declares any. A config depends on its `includeConfig` targets. Missing paths are recorded with `FileEntry.MISSING`.
- **Freshness.** `Project.isFresh` checks the whole closure each time. Nothing is cached, so there is nothing to invalidate; `DependencyGraph.transitiveDependents` only orders work.
- **Indexing.** `Project.IndexStatus` goes `NOT_STARTED` → `WALKING` (on the io pool) → `BUILDING` (the walked files are added unbuilt, and files that are gone are released) → `READY` (every entry is fresh). The default project starts `READY`. `IndexProgress` runs from the first project that starts indexing until none is indexing.
- **Errors.** An exception in one file's stage sets `internalError` on that file only. An nf-lang analysis fails as a whole, so if the analysis of the batch's scripts throws, the scripts are analysed again on their own, with their includes, dependents first, and only the scripts whose analysis throws get an internal error (also the scripts that include such a script). A script in the closure of a successful analysis takes its results from it instead of being analysed again. An exception for the whole batch marks the batch built with no AST, so it is not rebuilt in a loop.
- **Diagnostics.** `DiagnosticsLedger.publish` converts each URI owner's diagnostics under the `ErrorReportingMode` (errors from `ERRORS`, warnings from `WARNINGS`, the hints of paranoid checks as information in `PARANOID`) and sends them only if they differ from the last publish. A diagnostic covers the full span that nf-lang reports, and its secondary labels become related information. An unbuilt owner keeps the last publish; a URI with no owner that had diagnostics gets one empty publish.
- **`lib/`.** Scripts are not compiled against `lib/`: the build indexes the class names declared there (`LibIndex`), and a name that `lib/` may declare resolves to an opaque class, with no members. Any change under `lib/` drops the project's index and bumps every script.
- **Plugin specs.** `PluginSpecs.lookup` returns the cached spec, or starts a fetch and reports it as pending; while it is pending, a plugin include is not reported as missing and unknown non-core config scopes are not reported. A fetched spec bumps the entries that looked it up: a config file for its scopes, a script for its plugin includes (the checks, and the plugin functions given to the analysis for the scripts of the batch; an included script from outside of the batch looked them up in its own build). A failed fetch is retried at most once per `PluginSpecs.RETRY_INTERVAL`.

## Feature providers

Providers implement the interfaces in `services` and are created per request in `NextflowLanguageServer` with a view from the `RequestContext`: a script provider gets a `ScriptView` (`ProjectView.scripts()`), a config provider a `ConfigView` (`ProjectView.configView()`), and `ConfigPreviewProvider` both. The files that the request's need covers are fresh; other files are as last built, so a `Need.FILE` request can see stale dependents. A view hands out nodes with their file (`Located`), since node ids are unique only within a file, and nodes and symbols are compared by identity, never with `equals`, which is deep for records. On-demand queries (`ScriptView.getAnalysis`) are made only for fresh files. A reference from a stale file holds a superseded declaration of a rebuilt file, so `Definitions` maps a script declaration to the one with the same kind and name in the last build of its file, and `References` matches script declarations by file, kind and name (locals and built-in declarations by identity; record fields, params of a params block and workflow outputs, which have no symbols, by the definition of each node with their name). The overloads of a function share its references, as calls and includes name it. Completion (`CompletionHelper`) takes the names in scope from the scope view of the resolution (`Resolution.scopeAt`: variables, deduplicated by name, and the DSL scopes), the declarations of the script and its includes, and the members of a receiver from its type (on-demand `typeOf`; `ConfigTypes` with the params of the config file in configs; the parameter schema for `params`); it also works in files with syntax errors, since every file is resolved. Semantic tokens (`SemanticTokensVisitor`) highlight a name by its symbol, a call as a function only if it refers to one declaration (or has a method target in a typed script or a type-checked config setting), and the literal parts of interpolated strings one line at a time. Formatting runs nf-lang's `Formatter` on the built AST and resolution; it refuses a file with syntax errors and output that the formatter reports as unsafe (`Formatter.Result.isValid`: a comment lost or altered, or syntax errors). The DAG preview (`DataflowVisitor`) tracks variables by name in block scopes and finds process and workflow calls through the resolution; the config preview prints setting values with `Formatter.format(Expr, ...)`. Providers that loop over the workspace take the `CancelChecker`. Results are mapped back to client URIs with `ClientUris`.

## Invariants

- **Engine state is touched only on the engine thread**, because nothing in `engine` is locked; engine entry points check the thread and throw otherwise.
- **Reader-thread handlers only canonicalize and submit**, so that the reader never blocks and messages enter the mailbox in client order.
- **Pool work captures only immutable copies and returns an `Event` on every path**, because results re-enter the engine only through the mailbox, and a walk that never returns leaves its folder indexing and its parked requests waiting.
- **Analysis runs on the engine thread**, because nf-lang analyses and their on-demand queries fill caches that are not thread-safe. Parsing runs on the read pool, because it is pure.
- **ASTs are immutable and analysis results live in side tables of the build that made them**, so a build can analyse the parsed scripts of fresh dependencies again, and a request reads the tables of the last build of each file.
- **A batch is dependency-closed and each stage runs over the whole batch in post-order**, because dependents read the resolved names and inferred types of their dependencies.
- **Every path an include could resolve to is a dependency, present or not**, because creating or deleting a file is detected only through these edges.
- **An input other than the text is bumped with `Project.bump`, not `Project.bumpText`**, because otherwise an entry with the same text keeps its previous build.
- **Input versions and stamps come from one shared sequence** (`Workspace.nextSeq`), so that a stamp that a dependent recorded never repeats.
- **The analysis of a batch is given every script that its scripts include, transitively** (the parsed scripts of the batch, and the last build of the others), because nf-lang reads no file itself: an include that it is not given is not found.
- **Code that holds a `FileEntry` checks that it is still the project's entry before mutating it**, because a build or a walk can release or replace the entry.
- **Whenever a request is parked, background work is scheduled**, because only background slices resume parked requests.
- **Diagnostics are sent only through `DiagnosticsLedger`**, because it deduplicates publishes and gives each URI exactly one owner.
- **Engine state is keyed by canonical URIs** (`Uris.canonical`), because clients spell the same file in several ways.
- **Views and `RequestContext` do not escape the request body**, because they are valid only while the engine state cannot change.
- **No Groovy on the runtime classpath** (`GroovyFreeTest`), because the bundle's runtime and startup are sized without it; only `src/spec` uses Groovy, at build time.
- **Every mailbox task contains its own errors**, because the executor swallows exceptions; a `VirtualMachineError` exits with status 1.
