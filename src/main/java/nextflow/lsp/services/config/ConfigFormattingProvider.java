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
package nextflow.lsp.services.config;

import java.net.URI;
import java.util.List;

import nextflow.lang.format.Formatter;
import nextflow.lang.format.FormattingOptions;
import nextflow.lsp.ast.ConfigView;
import nextflow.lsp.services.FormattingProvider;
import nextflow.lsp.util.Logger;
import org.eclipse.lsp4j.TextEdit;

/**
 * Provide formatting for a config file.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
public class ConfigFormattingProvider implements FormattingProvider {

    private static Logger log = Logger.getInstance();

    private ConfigView ast;

    public ConfigFormattingProvider(ConfigView ast) {
        this.ast = ast;
    }

    @Override
    public List<? extends TextEdit> formatting(URI uri, FormattingOptions options) {
        if( ast == null ) {
            log.error("ast cache is empty while providing formatting");
            return List.of();
        }

        if( !ast.hasAST(uri) || ast.hasSyntaxErrors(uri) ) {
            log.showError("Config file could not be formatted because it has syntax errors: " + uri);
            return List.of();
        }

        var result = Formatter.format(ast.getConfigFile(uri), ast.getResolution(uri), options);
        return FormattingProvider.textEdits(uri, ast.getSource(uri), result, "config file");
    }

}
