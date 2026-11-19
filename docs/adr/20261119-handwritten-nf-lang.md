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

- **nf-lang additions.** An incremental program (replace a module and invalidate it and its includers), analysis of modules with syntax errors (completion of `foo.` while the file is broken), public scopes for completion, on-demand call and property targets, a hook for plugin functions, and type inference for config expressions. These belong in nf-lang because they are about the language, and the linter or other tools can use them too.
- **Side tables instead of node metadata.** Analysis results are keyed by node id in tables owned by the build, so a request reads an immutable snapshot and a rebuild replaces it. Nodes are compared by identity or id, never by record equality.
- **`lib/`.** nf-lang no longer compiles `lib/`; it indexes the class names. Names of `lib/` classes still resolve, but member-level hover and completion on them are lost. The runtime still loads `lib/`, so this only affects editor features.
- **JSON.** Plugin specs, the registry and `nextflow_schema.json` are parsed with Gson instead of `groovy-json`.
- **Expected test changes.** Syntax error messages and ranges, warning ranges, formatter goldens where the nf-lang formatter changed (types printed as written, comment placement), and type display names.
- **Risks.** Analysis of malformed trees runs on every keystroke, so nf-lang hardens its resolver and checker against error nodes with a fuzz test, and the build keeps containing internal errors per file. Stale cross-module state after invalidation would show up as wrong references; on-demand queries only run on fresh entries.

## Links

- Refines [ADR 20261023](20261023-language-service-core.md) (the engine is unchanged; the build and views move to the new AST)
