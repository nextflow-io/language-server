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
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;

import nextflow.lang.diag.Severity;
import nextflow.lang.source.SourceFile;
import nextflow.lsp.ast.EntryDiagnostic;
import nextflow.lsp.services.ErrorReportingMode;
import nextflow.lsp.util.LanguageServerUtils;
import org.eclipse.lsp4j.Diagnostic;
import org.eclipse.lsp4j.DiagnosticRelatedInformation;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.DiagnosticSeverity;
import org.eclipse.lsp4j.MessageType;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.PublishDiagnosticsParams;
import org.eclipse.lsp4j.Range;

/**
 * The diagnostics last published for each file.
 *
 * Diagnostics are computed from the built entry of the file's
 * owner and published only if they differ from the last publish,
 * so a rebuild or re-scan never publishes a transient empty list.
 * A file without an owner gets one empty publish and is forgotten.
 *
 * Engine-confined.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
final class DiagnosticsLedger {

    static final String SOURCE = "nextflow";

    static final String INTERNAL_ERROR_MESSAGE = "Internal error while analysing this file; see the language server log";

    private record Published(List<Diagnostic> diagnostics, Integer version) {}

    private final Engine engine;

    private final Workspace workspace;

    private final Map<URI, Published> published = new HashMap<>();

    DiagnosticsLedger(Engine engine, Workspace workspace) {
        this.engine = engine;
        this.workspace = workspace;
    }

    /**
     * Publish the diagnostics of the given files where they changed.
     *
     * @param uris
     */
    void publish(Collection<URI> uris) {
        for( var uri : new TreeSet<>(uris) )
            publish(uri);
    }

    /**
     * Recompute and publish the diagnostics of every file that was
     * published before, plus the given files.
     *
     * @param uris
     */
    void republishAll(Collection<URI> uris) {
        var all = new TreeSet<>(published.keySet());
        all.addAll(uris);
        publish(all);
    }

    private void publish(URI uri) {
        var entry = workspace.owner(uri);
        var last = published.get(uri);
        if( entry == null ) {
            if( last != null && !last.diagnostics().isEmpty() )
                send(uri, List.of(), null);
            published.remove(uri);
            return;
        }
        // keep the last publish until the owner has built the file
        if( !entry.isBuilt() )
            return;
        var documents = engine.documents();
        var version = documents.isOpen(uri) ? entry.builtFromVersion : null;
        var diagnostics = diagnostics(entry, workspace.configuration().errorReportingMode());
        if( last == null && diagnostics.isEmpty() && version == null )
            return;
        if( last != null && last.diagnostics().equals(diagnostics) && Objects.equals(last.version(), version) )
            return;
        send(uri, diagnostics, version);
        published.put(uri, new Published(diagnostics, version));
    }

    private void send(URI uri, List<Diagnostic> diagnostics, Integer version) {
        engine.client().publishDiagnostics(new PublishDiagnosticsParams(clientUri(uri), diagnostics, version));
    }

    private String clientUri(URI uri) {
        return engine.documents().get(uri)
            .map(DocumentStore.OpenDocument::clientUri)
            .orElse(uri.toString());
    }

    /**
     * Convert the diagnostics of an entry to LSP diagnostics.
     *
     * @param entry
     * @param mode
     */
    private List<Diagnostic> diagnostics(FileEntry entry, ErrorReportingMode mode) {
        var result = new ArrayList<Diagnostic>();
        if( entry.internalError != null && mode != ErrorReportingMode.OFF ) {
            var range = new Range(new Position(0, 0), new Position(0, 0));
            result.add(new Diagnostic(range, INTERNAL_ERROR_MESSAGE, DiagnosticSeverity.Warning, SOURCE));
        }
        var source = entry.source();
        if( source == null )
            return result;
        for( var d : entry.diagnostics ) {
            if( !mode.isRelevant(d.severity()) )
                continue;
            var range = LanguageServerUtils.toRange(source, d.span());
            if( range == null ) {
                engine.log(MessageType.Error, entry.uri + ": invalid range for diagnostic: " + d.message());
                continue;
            }
            var diagnostic = new Diagnostic(range, d.message(), severity(d.severity()), SOURCE);
            if( !d.related().isEmpty() )
                diagnostic.setRelatedInformation(relatedInformation(d, entry.uri, source));
            result.add(diagnostic);
        }
        return result;
    }

    private static DiagnosticSeverity severity(Severity severity) {
        return switch( severity ) {
            case ERROR -> DiagnosticSeverity.Error;
            case WARNING -> DiagnosticSeverity.Warning;
            case HINT -> DiagnosticSeverity.Information;
        };
    }

    private List<DiagnosticRelatedInformation> relatedInformation(EntryDiagnostic d, URI uri, SourceFile source) {
        var result = new ArrayList<DiagnosticRelatedInformation>();
        for( var label : d.related() ) {
            var range = LanguageServerUtils.toRange(source, label.span());
            if( range != null )
                result.add(new DiagnosticRelatedInformation(new Location(clientUri(uri), range), label.message()));
        }
        return result.isEmpty() ? null : result;
    }

}
