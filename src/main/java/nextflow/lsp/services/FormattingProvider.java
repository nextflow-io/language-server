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

import java.net.URI;
import java.util.List;

import nextflow.lang.format.Formatter;
import nextflow.lang.format.FormattingOptions;
import nextflow.lang.source.SourceFile;
import nextflow.lsp.util.LanguageServerUtils;
import nextflow.lsp.util.Logger;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.TextEdit;

public interface FormattingProvider {

    List<? extends TextEdit> formatting(URI uri, FormattingOptions options);

    /**
     * Get the edit that replaces a file with its formatted text, or
     * no edit if the text is unchanged or the formatter could not
     * format it safely (it would lose or alter comments, or break
     * the code).
     *
     * @param uri
     * @param source
     * @param result
     * @param kind the kind of file, for the error message
     */
    static List<TextEdit> textEdits(URI uri, SourceFile source, Formatter.Result result, String kind) {
        var oldText = source.text();
        var newText = result.text();
        if( newText.equals(oldText) )
            return List.of();

        if( !result.isValid() ) {
            var reason = !result.missingComments().isEmpty()
                ? "formatting would remove or alter comments"
                : "formatting would introduce syntax errors";
            Logger.getInstance().showError("Refusing to format " + kind + " because " + reason + " (please report this as a bug): " + uri);
            return List.of();
        }

        var range = new Range(new Position(0, 0), LanguageServerUtils.toPosition(source, oldText.length()));
        return List.of( new TextEdit(range, newText) );
    }

}
