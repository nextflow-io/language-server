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
package nextflow.lsp.util;

import java.net.URI;

import nextflow.lang.source.SourceFile;
import nextflow.lang.source.Span;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;

/**
 * Conversions between nf-lang source offsets and LSP positions,
 * which count characters in UTF-16 code units, like source offsets.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
public class LanguageServerUtils {

    /**
     * Get the position of an offset in a source file.
     *
     * @param source
     * @param offset
     */
    public static Position toPosition(SourceFile source, int offset) {
        var clamped = Math.max(0, Math.min(offset, source.text().length()));
        var line = source.line(clamped);
        return new Position(line - 1, clamped - source.lineStart(line));
    }

    /**
     * Get the offset of a position in a source file. A character past
     * the end of its line maps to the line end, and a line past the
     * last line maps to the end of the text.
     *
     * @param source
     * @param position
     */
    public static int toOffset(SourceFile source, Position position) {
        var line = Math.max(0, position.getLine()) + 1;
        if( line > source.lineCount() )
            return source.text().length();
        var start = source.lineStart(line);
        var end = source.lineEnd(line);
        var character = Math.max(0, position.getCharacter());
        return character < end - start ? start + character : end;
    }

    /**
     * Get the range of a span in a source file, or null if the span
     * is {@link Span#NONE}.
     *
     * @param source
     * @param span
     */
    public static Range toRange(SourceFile source, Span span) {
        if( span == null || span.isNone() )
            return null;
        return new Range(toPosition(source, span.start()), toPosition(source, span.end()));
    }

    /**
     * Get the location of a span in a file, or null if the span is
     * {@link Span#NONE}.
     *
     * @param uri
     * @param source
     * @param span
     */
    public static Location toLocation(URI uri, SourceFile source, Span span) {
        var range = toRange(source, span);
        return range != null ? new Location(uri.toString(), range) : null;
    }

}
