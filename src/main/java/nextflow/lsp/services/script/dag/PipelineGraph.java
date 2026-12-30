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
package nextflow.lsp.services.script.dag;

import java.util.List;

import org.eclipse.lsp4j.Location;

/**
 * The process graph of a workflow, with every subworkflow call expanded.
 *
 * This is the response of the `previewPipeline` command, so the names of the
 * components are part of its interface. Components that are null are omitted.
 *
 * @param nodes
 * @param edges
 * @param subworkflows
 * @param scripts       the scripts that the graph was built from
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
public record PipelineGraph(
    List<Node> nodes,
    List<Edge> edges,
    List<Subworkflow> subworkflows,
    List<Script> scripts
) {

    /**
     * @param id
     * @param kind          `process`, `input`, `output`, or `workflow` for a
     *                      workflow call that can't be expanded
     * @param name          the fully qualified name of a call, or the name of
     *                      an input or output
     * @param parent        the id of the subworkflow that contains the node, or
     *                      null if it is in the requested workflow
     * @param definition    null for inputs and outputs
     * @param call          null for inputs and outputs
     * @param conditions    null for inputs and outputs
     */
    public static record Node(
        String id,
        String kind,
        String name,
        String parent,
        Location definition,
        Location call,
        List<Condition> conditions
    ) {}

    public static record Edge(String source, String target) {}

    public static record Subworkflow(
        String id,
        String name,
        String parent,
        Location definition,
        Location call,
        List<Condition> conditions
    ) {}

    /**
     * A condition of a branch that contains a call.
     *
     * @param text
     * @param negated   whether the call is in the else branch
     * @param location
     */
    public static record Condition(String text, boolean negated, Location location) {}

    public static record Script(String uri, boolean errors) {}

}
