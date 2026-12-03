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
package nextflow.lsp.ast;

import java.util.List;

import nextflow.lang.diag.Diagnostic;
import nextflow.lang.diag.ErrorCode;
import nextflow.lang.diag.Label;
import nextflow.lang.diag.Severity;
import nextflow.lang.source.Span;

/**
 * A diagnostic of a built file: one of nf-lang, or of a check of the
 * language server.
 *
 * @param code the nf-lang error code, or null for a check of the language server
 * @param related secondary labels, in the same file
 * @param syntax whether it is a syntax error
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
public record EntryDiagnostic(
    Severity severity,
    ErrorCode code,
    String message,
    Span span,
    List<Label> related,
    boolean syntax
) {

    public EntryDiagnostic {
        related = List.copyOf(related);
    }

    /**
     * Convert a diagnostic of nf-lang, with its hint appended to the
     * message, as in the output of `nextflow lint`.
     *
     * @param d
     * @param syntax
     */
    public static EntryDiagnostic of(Diagnostic d, boolean syntax) {
        var message = d.hint() != null ? d.message() + " -- " + d.hint() : d.message();
        return new EntryDiagnostic(d.severity(), d.code(), message, d.span(), d.secondary(), syntax);
    }

    /**
     * A diagnostic of a check of the language server.
     *
     * @param severity
     * @param message
     * @param span
     */
    public static EntryDiagnostic of(Severity severity, String message, Span span) {
        return new EntryDiagnostic(severity, null, message, span, List.of(), false);
    }

    public boolean isError() {
        return severity == Severity.ERROR;
    }

}
