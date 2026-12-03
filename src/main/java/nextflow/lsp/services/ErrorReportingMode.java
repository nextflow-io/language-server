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
package nextflow.lsp.services;

import nextflow.lang.diag.Severity;

/**
 * Which diagnostics are reported: none, errors, errors and warnings,
 * or also the hints of paranoid checks.
 */
public enum ErrorReportingMode {
    OFF,
    ERRORS,
    WARNINGS,
    PARANOID;

    public boolean isRelevant(Severity severity) {
        return switch( severity ) {
            case ERROR -> this != OFF;
            case WARNING -> compareTo(WARNINGS) >= 0;
            case HINT -> this == PARANOID;
        };
    }
}
