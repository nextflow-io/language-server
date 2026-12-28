# Provide the graph of a whole pipeline

- Authors: Ben Sherman, George Marchment
- Status: accepted
- Date: 2026-12-23

## Summary

Add a command that returns the process graph of a workflow, with every subworkflow call expanded, as structured data. Clients can use it to draw a whole pipeline, for example as a metro map.

## Problem statement

The DAG preview shows one workflow at a time. A subworkflow call is a single node, so the preview of an nf-core `main.nf` shows a handful of boxes and none of the processes that do the work. The response is a Mermaid diagram, so a client can't draw it any other way.

[MetroFlow](https://gitlab.pasteur.fr/sharefair/metroflow) draws a whole pipeline as an interactive metro map: processes are stations, channels are lines, and subworkflows are boxes that can be collapsed. [#151](https://github.com/nextflow-io/language-server/pull/151) supports it with a `previewDagJson` command that returns the dataflow graphs and source code of one script. The VS Code extension calls it for each script of the pipeline and joins the results. That works, but it has drawbacks:

- The rules for joining scripts (matching arguments to takes and emits to outputs, include aliases, recursion) are in the extension, away from the analysis that they depend on. Another client would have to implement them again.
- A pipeline takes one request per script. The files can change between requests, so the parts may not match each other.
- The response contains source code but no locations, so the extension searches the text of a file to find a definition or a condition.

Measured with #151 on the current nf-core pipelines:

| Pipeline | Requests | Response size | of which source code |
|---|---|---|---|
| nf-core/rnaseq | 106 | 682 KB | 339 KB |
| nf-core/sarek | 207 | 1225 KB | 590 KB |

## Goals

- Return the process graph of an entry workflow or a named workflow, across all the scripts that it includes, in one response.
- Give the client enough to navigate to every process, subworkflow, and condition.
- Return a usable graph when an included script has errors.
- Keep the response independent of any renderer.

## Non-goals

- Layout, colors, and collapsing. These belong to the client.
- Where the MetroFlow code lives, and whether it replaces the Mermaid preview. These are decisions for the VS Code extension.
- Evaluating conditions. Every branch is included, and conditions are shown as source text.
- Showing operators and intermediate variables. The DAG preview shows the variables of a single workflow in verbose mode, and no preview shows operators.
- Naming the output that an edge comes from. Named process outputs are on their way out of the language.

## Considered options

### One graph per script, joined by the client

This is the design of #151.

- Good, because it is already implemented and works.
- Good, because a client can cache each script, and request only the scripts that changed.
- Bad, because every client has to implement the joining rules.
- Bad, because the response has to expose the internals of the dataflow graph, such as control nodes and `take:` / `emit:` labels, which makes them hard to change.

### One graph for the whole pipeline, joined by the server

- Good, because the joining rules are next to the dataflow analysis, and can be tested with it.
- Good, because one request sees one consistent state of the files.
- Bad, because every update recomputes the whole graph, on the engine thread.

### A metro map from the server

The server returns the input format of MetroFlow, including station positions.

- Good, because the client only has to draw it.
- Bad, because it ties the server to one renderer.
- Bad, because the layout depends on what the client shows, such as font sizes and collapsed subworkflows.

## Solution

Add a `nextflow.server.previewPipeline` command, which joins the scripts on the server and returns one process graph. It replaces the `previewDagJson` command proposed in #151.

## Core capabilities

### Command

The arguments are the URI of a script and the name of a workflow, or null for the entry workflow. These are the same arguments as `previewDag`, so both can be offered as code lenses on a workflow.

The command needs `Need.FILE`: the request file and its transitive dependencies, which include every script that the graph can reach. It doesn't wait for the project to be indexed, and needs no change to the engine.

### Graph

The response is a flat list of nodes, edges, and subworkflows.

- A **node** is a process call, or an input or output of the requested workflow. Inputs and outputs are the params and published outputs of an entry workflow, or the takes and emits of a named workflow. An input is included only if its value reaches another node, not if it only affects a condition.
- An **edge** connects two nodes when the output of one can reach the other through any number of channels, operators, and subworkflow calls, without passing through another process.
- A **subworkflow** is a workflow call. Nodes and subworkflows refer to the subworkflow that contains them with `parent`.

A process or subworkflow is identified by its fully qualified name, such as `RNASEQ:ALIGN_STAR:SAMTOOLS_SORT`, which uses include aliases as Nextflow does at runtime. This is also the qualified name that `previewConfig` takes, so a client can open the resolved config of a process from the graph. The same name can be called in two branches of an if statement, so the identifier of a later call gets a suffix (`#2`), and `name` is always the name without it. When a named workflow is requested, its name is the first part of the qualified names, as if it was called from an entry workflow.

Edges are always between nodes, never subworkflows. To draw a collapsed subworkflow, a client replaces the endpoints inside it with the subworkflow and removes duplicates. No request is needed to collapse or expand.

### Conditions

A node or subworkflow lists the conditions of the branches that contain its call, outermost first, each with its source text, whether it is negated (an `else` branch), and its location. It lists only the conditions in the workflow that calls it. The conditions of its parents apply to it too, and a client collects them through `parent`.

### Locations

Nodes, subworkflows, and conditions have an LSP `Location` instead of source code. A client that shows the source reads it from the document. A process or subworkflow has two locations: `definition`, and `call`. As with every response, URIs are mapped back to client URIs.

### Errors

If the requested script has errors, the response has an `error` message instead of a `result`, like the other previews.

If an included script has errors, the workflows that it defines can't be expanded. A call to one of them is a node of kind `workflow`, connected like a process. The same applies to a recursive call. `scripts` lists every script that the graph was built from, and whether it has errors, so that the client can show a warning.

### Updates

The server doesn't push updates. A client requests the graph again when one of the files in `scripts` is saved.

## Example

`main.nf`:

```nextflow
include { ALIGN } from './align.nf'

params {
    reads: Path
    skip_qc: Boolean
}

workflow {
    ALIGN(params.reads)
    if( !params.skip_qc ) {
        QC(ALIGN.out.bam)
    }
}
```

where `QC` is a process defined further down, and `ALIGN` calls the processes `STAR` and then `SORT`, and emits the output of `SORT` as `bam`. Locations are shortened to the file and line:

```json
{
  "result": {
    "nodes": [
      { "id": "params.reads", "kind": "input", "name": "reads" },
      {
        "id": "ALIGN:STAR",
        "kind": "process",
        "name": "ALIGN:STAR",
        "parent": "ALIGN",
        "definition": "star.nf:1",
        "call": "align.nf:9",
        "conditions": []
      },
      {
        "id": "ALIGN:SORT",
        "kind": "process",
        "name": "ALIGN:SORT",
        "parent": "ALIGN",
        "definition": "sort.nf:1",
        "call": "align.nf:10",
        "conditions": []
      },
      {
        "id": "QC",
        "kind": "process",
        "name": "QC",
        "definition": "main.nf:16",
        "call": "main.nf:11",
        "conditions": [
          { "text": "!params.skip_qc", "negated": false, "location": "main.nf:10" }
        ]
      }
    ],
    "edges": [
      { "source": "params.reads", "target": "ALIGN:STAR" },
      { "source": "ALIGN:STAR", "target": "ALIGN:SORT" },
      { "source": "ALIGN:SORT", "target": "QC" }
    ],
    "subworkflows": [
      {
        "id": "ALIGN",
        "name": "ALIGN",
        "definition": "align.nf:4",
        "call": "main.nf:9",
        "conditions": []
      }
    ],
    "scripts": [
      { "uri": "main.nf", "errors": false },
      { "uri": "align.nf", "errors": false },
      { "uri": "star.nf", "errors": false },
      { "uri": "sort.nf", "errors": false }
    ]
  }
}
```

`skip_qc` is not a node, because it only affects a condition and its value doesn't reach a process.

## Rationale & discussion

### Implementation

`DataflowVisitor` builds one dataflow graph per workflow, as for the DAG preview, but adds a node for each take and emit of a workflow call. `PipelineGraphBuilder` starts from the requested workflow, copies the graph of each callee and connects it to the takes and emits of the call. Then it connects the processes, inputs, and outputs through everything in between. The joining rules come from the TypeScript code of the [extension branch](https://github.com/George-Marchment/vscode-language-nextflow/tree/metroflow-without-bioflow).

A script is visited once per request, even if its workflows are called many times.

### Cost on the engine thread

The graph is computed on the engine thread, so it delays other requests such as hover and completion. Measured in the client, on a server that has finished indexing:

| Pipeline | Scripts | First request | Later requests | Response size |
|---|---|---|---|---|
| nf-core/rnaseq | 106 | 71 ms | 15-40 ms | 425 KB |
| nf-core/sarek | 212 | 92 ms | 20-60 ms | 1110 KB |

This is fast enough to compute the graph from scratch each time. If that changes, the dataflow graphs of each script can be cached by its stamp. The command takes the `CancelChecker`, and checks it for each subworkflow call.

### Size of the graph

Removing the nodes between processes multiplies edges, because every process that feeds a mixed channel is connected to every process that reads it. With the fix in [#204](https://github.com/nextflow-io/language-server/pull/204), rnaseq has 180 processes and 1,405 edges between them, and sarek has 353 processes and 3,583 edges.

Laying out the expanded graph of sarek with Graphviz took 29 s (measured with #151, which had 3,456 edges). The collapsed graph is much smaller:

| Pipeline | Subworkflows expanded | Nodes | Edges |
|---|---|---|---|
| nf-core/rnaseq | one level | 3 | 3 |
| | two levels | 69 | 304 |
| | all | 180 | 1,405 |
| nf-core/sarek | one level | 6 | 8 |
| | two levels | 50 | 176 |
| | all | 353 | 3,583 |

A client should therefore start with subworkflows collapsed, and lay out only what is shown. This is why collapsing must not need another request.

### Precision

The graph is an approximation, and prefers an extra edge to a missing one. For example, when a workflow is assigned to a variable (`x = ALIGN`) and its output is used through the variable (`x.out.bam`), the edge comes from every output of the workflow. This can be improved in `DataflowVisitor` without changing the response.

## Open questions

- Should `previewDag` be removed once the pipeline graph can replace it? It is the only preview that shows conditions as nodes and intermediate variables, and its output can be pasted into Markdown.

## Links

- [#151](https://github.com/nextflow-io/language-server/pull/151): expanded subworkflow calls and the `previewDagJson` command
- [#204](https://github.com/nextflow-io/language-server/pull/204): missing edges for conditional assignments
- [Preview the resolved config for a process](20260916-preview-resolved-process-config.md)
