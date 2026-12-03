# Migrate to the Groovy-free nf-lang

- Authors: Ben Sherman
- Status: accepted
- Date: 2026-11-19

## Summary

nf-lang is replacing its ANTLR parser and Groovy AST with a hand-written parser, an AST of Java records, and analysis results in side tables ([Nextflow ADR 20261118](https://github.com/nextflow-io/nextflow/blob/master/docs/adr/20261118-handwritten-parser.md)). Port the language server to the new nf-lang and remove Groovy from its runtime classpath.

## Problem Statement

The language server is built on Groovy: it compiles every file with a `GroovyClassLoader`, walks Groovy `ASTNode`s in every provider, stores analysis results in AST node metadata, and parses JSON with `JsonSlurper`. Its startup, indexing time, memory use and bundle size are all dominated by Groovy and ANTLR. The new nf-lang no longer exposes the Groovy AST or the visitors the language server uses, so it has to move with it.

## Goals

- No Groovy on the language server's runtime classpath.
- Keep every feature (diagnostics, hover, completion, definition, references, rename, symbols, call hierarchy, semantic tokens, formatting, previews, code actions).
- Faster indexing and lower memory than today.
- Keep the engine design of [ADR 20261023](20261023-language-service-core.md): single engine thread, rebuild from text, per-file freshness.

## Non-goals

- Changing the engine, threading or the protocol surface.
- Matching the old diagnostics exactly. Syntax errors follow nf-lang's messages, and warning ranges cover the full span of the offending node.
- `src/spec` (`SpecWriter`) runs the real Nextflow runtime at build time and keeps Groovy.

## Solution

Consume the new nf-lang (`26.11.0-edge` from a dedicated local Maven repository until it is released) and rewrite the build, views and providers onto its records, `Resolution`/`Typing` side tables, `Stdlib` type model and `Formatter`. The capabilities the language server needs and nf-lang lacks are added to nf-lang itself.

## Rationale & discussion

- **nf-lang additions.** A way to analyse modules that the caller parsed (planned as an incremental program; see the implementation notes), analysis of modules with syntax errors (completion of `foo.` while the file is broken), public scopes for completion, on-demand call and property targets, a hook for plugin functions, and type inference for config expressions. These belong in nf-lang because they are about the language, and the linter or other tools can use them too.
- **Side tables instead of node metadata.** Analysis results are keyed by node id in tables owned by the build, so a request reads an immutable snapshot and a rebuild replaces it. Nodes are compared by identity or id, never by record equality.
- **`lib/`.** nf-lang no longer compiles `lib/`; it indexes the class names. Names of `lib/` classes still resolve, but member-level hover and completion on them are lost. The runtime still loads `lib/`, so this only affects editor features.
- **JSON.** Plugin specs, the registry and `nextflow_schema.json` are parsed with Gson instead of `groovy-json`.
- **Expected test changes.** Syntax error messages and ranges, warning ranges, formatter goldens where the nf-lang formatter changed (types printed as written, comment placement), and type display names.
- **Risks.** Analysis of malformed trees runs on every keystroke, so nf-lang hardens its resolver and checker against error nodes with a fuzz test, and the build keeps containing internal errors per file. Stale cross-module state after invalidation would show up as wrong references; on-demand queries only run on fresh entries.

## Implementation notes

- **No incremental analysis.** nf-lang got a thread-safe parse entry (`Module.parse`) and a `ScriptAnalysis` that accepts parsed modules, instead of an incremental program. Each build runs one new analysis over the scripts of its batch and the parsed scripts they include, transitively; cross-build identity is by declaration (file, kind and name), never by symbol objects.
- **Build.** The runtime classpath is nf-lang, lsp4j and Gson. Groovy, `groovy-json`, `groovy-yaml`, `groovy-templates`, SnakeYAML and the ANTLR runtime are gone; the `groovy` plugin compiles only `src/spec`. `GroovyFreeTest` keeps it that way.
- **Bundle.** The `jlink` image has every Java SE module (`java.se`, without the native libraries of `java.desktop`), since nf-lang reflects the JDK classes that scripts name and reports a missing `java.*` class as undefined: with only the modules that `jdeps` finds, `java.lang.management.ManagementFactory` or `java.awt.Color` were false errors in the bundle. This costs about 24 MB unpacked and 8 MB in the archive, and the bundle is still smaller than with Groovy.
- **Before merging.** The build reads nf-lang `26.11.0-edge` from a dedicated local repository (`build.gradle`: the `exclusiveContent` repository, `-PnfLangRepo`, default `../worktrees/nextflow/handwritten-parser/nextflow/build/nf-lang-repo`; `Makefile`: `NF_LANG_DIR`, `NF_LANG_REPO`, the `nf-lang` target), because Nextflow master publishes the same version to `~/.m2` without these changes. Once nf-lang with these changes is released, depend on that version from Maven, remove the repository, the `nf-lang` target and `-PnfLangRepo`, and update CONTRIBUTING.md, AGENTS.md and GLOSSARY.md (nf-lang).

User-visible changes (there is no changelog; carry these into the release notes):

- **`lib/` classes.** Their names resolve, but hover shows only `type Name`, and their members have no hover, completion or definition.
- **Syntax errors.** Messages are nf-lang's (`message -- hint`), every syntax error of a file is reported (not only the first), and some forms are newly accepted or rejected. Warnings cover the full span of the offending node instead of its first token.
- **Files with syntax errors** are still resolved: hover, completion, definition and the code lenses keep working while a file is being edited (the DAG and config preview lenses answer that the script has errors). Only syntax errors are reported for such a file; the checks of the language server (plugin includes, parameter schema, config spec) wait until it parses.
- **Completion** works after a dot while the line is incomplete (`channel.`, `task.`, `params.` from the parameter schema, also when the next line continues the expression), lists each name once, and in a config file `params.` lists the params of the file. Members of a local whose type is only inferred are still not completed while the file has syntax errors or is untyped.
- **References and rename** work from call sites and include the type annotations that name a record or enum; references of built-in variables and methods cover the workspace. Rename of an interpolated `$name` replaces the name (it used to be off by one).
- **Rename** refuses record fields and params of a params block, which are also named outside the script (record arguments, config, command line); previously only the declaration was renamed. Renaming an include alias renames every use of the alias in that script, and renaming a function renames all of its overloads.
- **Config values are no longer type-checked as Groovy expressions.** Errors such as `'2' as Integer` (cannot be cast), `1.hour` (unrecognized property) or inconsistent list element types are not reported; type warnings against the config spec remain.
- **Plugin include problems** (unknown plugin, unknown function) are warnings, so they are hidden in the `errors` reporting mode, and they no longer prevent the DAG preview.
- **Previews.** DAGs render for workflows where the old build failed: plugin include warnings, type errors of the old checker that nf-lang does not report, and old internal errors. The config preview prints multi-line values without runs of blank lines. Every DAG that rendered before is unchanged.
- **Formatting** follows nf-lang's formatter: an entry or take-less workflow gets no blank line before `main:`, types are printed as written (`as int`), and comments in list and method-chain arguments and before section labels are attached differently. Output that the formatter reports as unsafe is refused, as before.
- **Call hierarchy** is no longer offered on directives, legacy input/output qualifiers (`tag`, `val`) or section labels.
- **Parameter schemas** (`nextflow_schema.json`) must be strict JSON (no comments, trailing commas or trailing content), as at run time.
- **Type names** in hover and completion follow nf-lang (`Iterable collect(...)` without type arguments on the owner, `values...` without `: ?`), and built-in descriptions come from nf-lang 26.11.
- **Standalone bundle.** The runtime has every Java SE module, so every `java.*` class resolves as before; classes of JDK-specific modules (`com.sun.*`, `jdk.*`) have the unknown type, without an error. The archive is 32 MB (38 MB with Groovy).

## Links

- Refines [ADR 20261023](20261023-language-service-core.md) (the engine is unchanged; the build and views move to the new AST)
