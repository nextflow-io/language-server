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
package nextflow.lsp.services.script;

import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import nextflow.lang.ast.ConfigStmt;
import nextflow.lang.ast.Decl;
import nextflow.lang.ast.Directive;
import nextflow.lang.ast.Expr;
import nextflow.lang.ast.Node;
import nextflow.lang.format.Formatter;
import nextflow.lang.format.FormattingOptions;
import nextflow.lang.resolve.ConfigResolver;
import nextflow.lang.resolve.Resolution;
import nextflow.lang.source.SourceFile;
import nextflow.lsp.ast.ConfigView;
import nextflow.lsp.ast.ScriptView;
import org.eclipse.lsp4j.jsonrpc.CancelChecker;

/**
 * Resolve the config settings that apply to a process, as a cascade of
 * layers ordered by precedence, with the winning layer for each directive
 * marked as active.
 *
 * The cascade is static -- values are rendered as source text rather than
 * evaluated, since the language server has no config evaluator.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
public class ConfigPreviewProvider {

    private static final FormattingOptions FORMATTING_OPTIONS = new FormattingOptions(4, true);

    /**
     * Precedence layers, weakest first. See "Selector priority" in the
     * Nextflow config docs: the process scope fills in whatever is still
     * unset, then the process body, then label selectors, then name
     * selectors. A name selector is ranked by the name it matched, so
     * RANK_WITH_NAME is the weakest of three adjacent layers.
     */
    private static final int RANK_PROCESS_SCOPE = 0;
    private static final int RANK_PROCESS_BODY = 1;
    private static final int RANK_WITH_LABEL = 2;
    private static final int RANK_WITH_NAME = 3;

    /**
     * Nextflow appends these directives rather than overriding them, so every
     * layer applies and none of them wins. See REPEATABLE_DIRECTIVES in
     * ProcessConfigBuilder in the Nextflow runtime.
     */
    private static final Set<String> REPEATABLE_DIRECTIVES = Set.of("label", "module", "pod", "publishDir");

    private ScriptView scriptAst;

    private ConfigView configAst;

    private CancelChecker cancelChecker;

    public ConfigPreviewProvider(ScriptView scriptAst, ConfigView configAst, CancelChecker cancelChecker) {
        this.scriptAst = scriptAst;
        this.configAst = configAst;
        this.cancelChecker = cancelChecker;
    }

    /**
     * Preview the config settings that apply to a process.
     *
     * @param documentUri
     * @param processName
     * @param profiles
     *      The config profiles to apply, in order of increasing precedence.
     * @param qualifiedName
     *      The name of the invocation to preview, including the scope of the
     *      enclosing workflows, or null to preview the process on its own.
     */
    public Map<String,Object> previewConfig(String documentUri, String processName, List<String> profiles, String qualifiedName) {
        var uri = URI.create(documentUri);
        if( !scriptAst.hasAST(uri) || scriptAst.hasErrors(uri) )
            return Map.of("error", "Config preview cannot be shown because the script has errors.");

        var processNode = scriptAst.getDeclarations(uri, Decl.Process.class).stream()
            .filter(pn -> pn.name().text().equals(processName))
            .findFirst()
            .orElse(null);
        if( processNode == null )
            return Map.of("error", "Process '" + processName + "' was not found.");

        var rootConfig = rootConfigUri();
        if( rootConfig == null )
            return Map.of("error", "Config preview cannot be shown because the workspace has no nextflow.config file.");
        var activeProfiles = profiles != null ? profiles : List.<String>of();
        var labels = labels(uri, processNode);
        var names = selectorNames(processName, qualifiedName);

        var collector = new ConfigCollector();
        collector.walk(rootConfig, null, List.of(), null);
        // an unresolved include leaves out settings that may well be the ones
        // that win, so the cascade would be wrong rather than incomplete
        if( collector.errored != null )
            return Map.of("error", "Config preview cannot be shown because " + relativePath(collector.errored, rootConfig) + " has errors.");

        var entries = new ArrayList<>(collector.entries);
        entries.addAll(bodyEntries(uri, processNode));

        var ranked = entries.stream()
            .filter(entry -> matchesProfile(entry, activeProfiles))
            .map(entry -> rank(entry, names, labels))
            .filter(Objects::nonNull)
            .toList();
        var applied = ranked.stream()
            .sorted(strength(ranked, activeProfiles))
            .toList();

        var result = new LinkedHashMap<String,Object>();
        result.put("process", qualifiedName != null ? qualifiedName : processName);
        result.put("labels", labels);
        result.put("profiles", List.copyOf(collector.profileNames));
        result.put("activeProfiles", activeProfiles);
        result.put("directives", directives(applied, rootConfig));
        return Map.of("result", result);
    }

    /**
     * Find the root config file of the workspace, which is the topmost
     * `nextflow.config` in the config cache.
     */
    private URI rootConfigUri() {
        return configAst.getUris().stream()
            .filter(uri -> uri.getPath() != null && uri.getPath().endsWith("/nextflow.config"))
            .min(Comparator.comparingInt(uri -> uri.getPath().length()))
            .orElse(null);
    }

    private List<String> labels(URI uri, Decl.Process node) {
        var source = scriptAst.getSource(uri);
        var result = new ArrayList<String>();
        for( var directive : node.directives() ) {
            if( !"label".equals(directive.name().text()) || directive.args().size() != 1 )
                continue;
            var arg = directive.args().get(0);
            if( arg instanceof Expr.StrLit sl )
                result.add(sl.value());
            else if( arg instanceof Expr.IntLit || arg instanceof Expr.FloatLit || arg instanceof Expr.BoolLit )
                result.add(source.text(arg.span()));
        }
        return result;
    }

    /**
     * Collect the directives declared in the process definition. They are
     * overridden by config selectors but take precedence over the plain
     * process scope.
     *
     * @param node
     */
    private List<Entry> bodyEntries(URI uri, Decl.Process node) {
        var source = scriptAst.getSource(uri);
        var resolution = scriptAst.getResolution(uri);
        var result = new ArrayList<Entry>();
        for( var directive : node.directives() ) {
            var name = directive.name().text();
            if( name.isEmpty() )
                continue;
            result.add(new Entry(name, formatArguments(directive, source, resolution), "process body", RANK_PROCESS_BODY, null, uri, line(source, directive), result.size()));
        }
        return result;
    }

    /**
     * Get the 1-based line of a node.
     *
     * @param source
     * @param node
     */
    private static int line(SourceFile source, Node node) {
        return source.line(node.span().start());
    }

    private static boolean matchesProfile(Entry entry, List<String> activeProfiles) {
        return entry.profile == null || activeProfiles.contains(entry.profile);
    }

    /**
     * Collect the names that a `withName` selector can match, in increasing
     * order of precedence: the process name, the include alias, and the
     * fully qualified name. The names are not de-duplicated, because the
     * position of a name is its rank.
     *
     * @param processName
     * @param qualifiedName
     */
    private static List<String> selectorNames(String processName, String qualifiedName) {
        if( qualifiedName == null )
            return List.of(processName);
        var alias = qualifiedName.substring(qualifiedName.lastIndexOf(':') + 1);
        return List.of(processName, alias, qualifiedName);
    }

    /**
     * Rank an entry against a process, or return null if it does not apply.
     *
     * @param entry
     * @param names
     * @param labels
     */
    private static Entry rank(Entry entry, List<String> names, List<String> labels) {
        if( entry.rank == RANK_WITH_LABEL )
            return matchesLabels(labels, selectorPattern(entry.source)) ? entry : null;
        if( entry.rank != RANK_WITH_NAME )
            return entry;
        // a selector can match more than one name, and the strongest name it
        // matches is the one that decides the winner
        var pattern = selectorPattern(entry.source);
        int matched = -1;
        for( int i = 0; i < names.size(); i++ ) {
            if( matchesSelector(names.get(i), pattern) )
                matched = i;
        }
        return matched < 0 ? null : entry.withRank(RANK_WITH_NAME + matched);
    }

    private static String selectorPattern(String source) {
        return source.substring(source.indexOf(':') + 1).trim();
    }

    /**
     * Order entries from weakest to strongest: by precedence layer, then by
     * the order in which the setting was declared, then by profile (later
     * profiles override earlier ones).
     *
     * A profile is merged into the config before the selectors are applied,
     * so a profile overrides a setting in place rather than moving it to the
     * end of the config. Entries that overwrite each other are therefore
     * ordered by where the setting first appears, not by where the profile
     * that overrides it appears.
     *
     * @param entries
     * @param activeProfiles
     */
    private static Comparator<Entry> strength(List<Entry> entries, List<String> activeProfiles) {
        var positions = new HashMap<String,Integer>();
        for( var entry : entries )
            positions.merge(position(entry), entry.seq, Math::min);
        return Comparator
            .comparingInt((Entry entry) -> entry.rank)
            .thenComparingInt(entry -> positions.get(position(entry)))
            .thenComparingInt(entry -> profileIndex(entry, activeProfiles))
            .thenComparingInt(entry -> entry.seq);
    }

    /**
     * Rank an entry by the profile that declared it. A setting from the base
     * config comes before any profile.
     *
     * @param entry
     * @param activeProfiles
     */
    private static int profileIndex(Entry entry, List<String> activeProfiles) {
        return entry.profile != null ? activeProfiles.indexOf(entry.profile) : -1;
    }

    /**
     * Identify the setting that an entry overwrites, i.e. the selector that
     * contains it and the directive that it sets.
     *
     * @param entry
     */
    private static String position(Entry entry) {
        return entry.rank + " " + entry.source + " " + entry.name;
    }

    /**
     * Group the applied entries by directive name, with the winning layer
     * first. Entries are given from weakest to strongest.
     *
     * @param applied
     * @param rootConfig
     */
    private List<Map<String,Object>> directives(List<Entry> applied, URI rootConfig) {
        var layers = new LinkedHashMap<String,List<Entry>>();
        for( var entry : applied )
            layers.computeIfAbsent(entry.name, (k) -> new ArrayList<>()).add(0, entry);

        return layers.entrySet().stream()
            .sorted(Map.Entry.comparingByKey())
            .map((e) -> {
                var repeats = REPEATABLE_DIRECTIVES.contains(e.getKey());
                var values = new ArrayList<Map<String,Object>>();
                for( var entry : e.getValue() )
                    values.add(layer(entry, repeats || values.isEmpty(), rootConfig));
                return Map.of("name", (Object) e.getKey(), "layers", values);
            })
            .toList();
    }

    private static Map<String,Object> layer(Entry entry, boolean active, URI rootConfig) {
        var result = new LinkedHashMap<String,Object>();
        result.put("value", entry.value);
        result.put("source", entry.source);
        result.put("profile", entry.profile);
        result.put("file", relativePath(entry.uri, rootConfig));
        result.put("uri", entry.uri.toString());
        result.put("line", entry.line);
        result.put("active", active);
        return result;
    }

    private static String relativePath(URI uri, URI rootConfig) {
        try {
            return Path.of(rootConfig).getParent().relativize(Path.of(uri)).toString();
        }
        catch( Exception e ) {
            return uri.toString();
        }
    }

    /**
     * Format the arguments of a directive, with the positional arguments
     * before the named arguments.
     *
     * @param directive
     * @param source
     * @param resolution
     */
    private static String formatArguments(Directive directive, SourceFile source, Resolution resolution) {
        var result = new ArrayList<String>();
        for( var arg : directive.args() ) {
            if( arg instanceof Expr expr )
                result.add(formatValue(expr, source, resolution));
        }
        for( var arg : directive.args() ) {
            if( arg instanceof Expr.NamedArg na )
                result.add(na.name().text() + ": " + formatValue(na.value(), source, resolution));
        }
        return String.join(", ", result);
    }

    private static String formatValue(Expr value, SourceFile source, Resolution resolution) {
        return Formatter.format(value, source, resolution, FORMATTING_OPTIONS).trim();
    }

    /**
     * Determine whether any of the given labels match the given
     * `withLabel` selector.
     *
     * Adapted from ProcessConfigBuilder in the Nextflow runtime.
     *
     * @param labels
     * @param pattern
     */
    private static boolean matchesLabels(List<String> labels, String pattern) {
        var isNegated = pattern.startsWith("!");
        var regex = compile(isNegated ? pattern.substring(1).trim() : pattern);
        if( regex == null )
            return false;
        // a process with no labels is matched against a single empty label
        for( var label : labels.isEmpty() ? List.of("") : labels ) {
            if( regex.matcher(label).matches() )
                return !isNegated;
        }
        return isNegated;
    }

    /**
     * Determine whether the given process name matches the given
     * `withName` selector.
     *
     * Adapted from ProcessConfigBuilder in the Nextflow runtime.
     *
     * @param name
     * @param pattern
     */
    private static boolean matchesSelector(String name, String pattern) {
        var isNegated = pattern.startsWith("!");
        var regex = compile(isNegated ? pattern.substring(1).trim() : pattern);
        if( regex == null )
            return false;
        return regex.matcher(name).matches() ^ isNegated;
    }

    private static Pattern compile(String pattern) {
        try {
            return Pattern.compile(pattern);
        }
        catch( PatternSyntaxException e ) {
            return null;
        }
    }

    /**
     * A single config setting in the `process` scope, or a directive in a
     * process definition.
     *
     * @param name      directive name, e.g. `cpus` or `ext.args`
     * @param value     the source text of the value
     * @param source    the layer that declared it, e.g. `withName:FOO`
     * @param rank      the precedence layer
     * @param profile   the enclosing config profile, or null for the base config
     * @param uri       the file that declared it
     * @param line
     * @param seq       the order in which it was declared
     */
    private static record Entry(
        String name,
        String value,
        String source,
        int rank,
        String profile,
        URI uri,
        int line,
        int seq
    ) {
        Entry withRank(int rank) {
            return new Entry(name, value, source, rank, profile, uri, line, seq);
        }
    }

    /**
     * A config file being walked, with what is needed to format its values.
     */
    private static record File(URI uri, SourceFile source, Resolution resolution) {
    }

    /**
     * Collect the settings in the `process` scope across a config file and
     * the config files that it includes.
     */
    private class ConfigCollector {

        private final List<Entry> entries = new ArrayList<>();

        private final Set<String> profileNames = new LinkedHashSet<>();

        private final Deque<URI> including = new ArrayDeque<>();

        private int seq = 0;

        /** The first config file found to have errors, if any. */
        private URI errored;

        void walk(URI uri, String profile, List<String> scope, String selector) {
            cancelChecker.checkCanceled();
            if( including.contains(uri) )
                return;
            // a config file that cannot be parsed is an error in its own right,
            // not a file with no settings in it
            var hasAST = configAst.hasAST(uri);
            if( errored == null && (!hasAST || configAst.hasSyntaxErrors(uri) || configAst.hasIncludeErrors(uri)) )
                errored = uri;
            if( !hasAST )
                return;
            including.push(uri);
            var file = new File(uri, configAst.getSource(uri), configAst.getResolution(uri));
            visit(configAst.getConfigFile(uri).stmts(), file, profile, scope, selector);
            including.pop();
        }

        private void visit(List<ConfigStmt> statements, File file, String profile, List<String> scope, String selector) {
            for( var stmt : statements ) {
                if( stmt instanceof ConfigStmt.Assign node )
                    visitAssign(node, file, profile, scope, selector);
                else if( stmt instanceof ConfigStmt.Scope node )
                    visitBlock(node, file, profile, scope, selector);
                // a selector block applies to the enclosing scope
                else if( stmt instanceof ConfigStmt.Selector node )
                    visit(node.body(), file, profile, scope, node.kind().text() + ":" + node.pattern().text());
                else if( stmt instanceof ConfigStmt.Include node )
                    visitInclude(node, file, profile, scope, selector);
            }
        }

        private void visitAssign(ConfigStmt.Assign node, File file, String profile, List<String> scope, String selector) {
            var names = new ArrayList<String>(scope);
            node.path().forEach(name -> names.add(name.text()));
            // a fully qualified name may specify the profile, e.g. profiles.docker.process.cpus
            if( names.size() > 2 && "profiles".equals(names.get(0)) ) {
                profile = names.get(1);
                profileNames.add(profile);
                names.subList(0, 2).clear();
            }
            if( names.size() < 2 || !"process".equals(names.get(0)) )
                return;
            var name = String.join(".", names.subList(1, names.size()));
            addEntry(name, formatValue(node.value(), file.source(), file.resolution()), node, file, profile, selector);
        }

        private void visitBlock(ConfigStmt.Scope node, File file, String profile, List<String> scope, String selector) {
            var name = node.name().text();
            // each block in the profiles scope is a profile
            if( scope.isEmpty() && "profiles".equals(name) ) {
                for( var stmt : node.body() ) {
                    if( !(stmt instanceof ConfigStmt.Scope child) )
                        continue;
                    var profileName = child.name().text();
                    profileNames.add(profileName);
                    visit(child.body(), file, profileName, List.of(), selector);
                }
                return;
            }
            var nested = new ArrayList<>(scope);
            nested.add(name);
            visit(node.body(), file, profile, nested, selector);
        }

        private void visitInclude(ConfigStmt.Include node, File file, String profile, List<String> scope, String selector) {
            if( !(node.path() instanceof Expr.StrLit sl) )
                return;
            URI includeUri;
            try {
                includeUri = ConfigResolver.includeUri(file.uri(), sl.value());
            }
            catch( RuntimeException e ) {
                return;
            }
            walk(includeUri, profile, scope, selector);
        }

        private void addEntry(String name, String value, Node node, File file, String profile, String selector) {
            int rank;
            String source;
            if( selector == null ) {
                rank = RANK_PROCESS_SCOPE;
                source = "process config";
            }
            else if( selector.startsWith("withLabel:") ) {
                rank = RANK_WITH_LABEL;
                source = selector;
            }
            else if( selector.startsWith("withName:") ) {
                rank = RANK_WITH_NAME;
                source = selector;
            }
            else {
                return;
            }
            entries.add(new Entry(name, value, source, rank, profile, file.uri(), line(file.source(), node), seq++));
        }

    }

}
