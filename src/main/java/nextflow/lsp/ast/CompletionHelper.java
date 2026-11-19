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

import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

import nextflow.lang.resolve.Scope;
import nextflow.lang.resolve.Symbol;
import nextflow.lang.types.MethodDecl;
import nextflow.lang.types.PropertyDecl;
import nextflow.lang.types.Stdlib;
import nextflow.lang.types.Type;
import nextflow.lang.types.TypeDecl;
import nextflow.script.dsl.OutputDsl;
import nextflow.script.dsl.ProcessDsl;
import org.eclipse.lsp4j.CompletionItem;
import org.eclipse.lsp4j.CompletionItemKind;
import org.eclipse.lsp4j.CompletionItemLabelDetails;
import org.eclipse.lsp4j.MarkupContent;
import org.eclipse.lsp4j.MarkupKind;

/**
 * Helper class for collecting completion proposals.
 *
 * @author Ben Sherman <bentshermann@gmail.com>
 */
public class CompletionHelper {

    private final int maxItems;

    private final List<CompletionItem> items = new ArrayList<>();

    private boolean incomplete = false;

    public CompletionHelper(int maxItems) {
        this.maxItems = maxItems;
    }

    public boolean addItem(CompletionItem item) {
        if( items.size() >= maxItems ) {
            incomplete = true;
            return false;
        }
        items.add(item);
        return true;
    }

    public List<CompletionItem> getItems() {
        return items;
    }

    public boolean isIncomplete() {
        return incomplete;
    }

    /**
     * Add the members of a type: its fields, constants, namespaces and
     * methods, either the static members of a class or the instance
     * members of a value.
     *
     * @param decl
     * @param isStatic
     * @param methodsOnly whether to add only the methods (for a call)
     * @param namePrefix
     */
    public void addMembers(TypeDecl decl, boolean isStatic, boolean methodsOnly, String namePrefix) {
        if( decl == null || decl.kind() == TypeDecl.Kind.OPAQUE || decl.javaClass() == Object.class )
            return;
        if( !methodsOnly ) {
            for( var property : decl.allProperties() ) {
                if( isStaticField(property) != isStatic && property.getter() == null )
                    continue;
                if( !addItemForProperty(property, namePrefix) )
                    return;
            }
        }
        for( var method : decl.allMethods() ) {
            if( method.isStatic() != isStatic )
                continue;
            if( !addItemForMethod(method, namePrefix) )
                return;
        }
    }

    /**
     * Add the instance members of a value of a given type.
     *
     * @param stdlib
     * @param type
     * @param methodsOnly whether to add only the methods (for a call)
     * @param namePrefix
     */
    public void addMembers(Stdlib stdlib, Type type, boolean methodsOnly, String namePrefix) {
        var record = stdlib.decl(nextflow.script.types.Record.class);
        if( type instanceof Type.RecordType rt ) {
            if( !methodsOnly )
                addFields(rt, namePrefix);
            addMembers(record, false, true, namePrefix);
        }
        else if( type instanceof Type.ClassType ct && ct.decl().kind() == TypeDecl.Kind.RECORD ) {
            addMembers(ct.decl(), false, methodsOnly, namePrefix);
            addMembers(record, false, true, namePrefix);
        }
        else if( type instanceof Type.ClassType ct ) {
            addMembers(ct.decl(), false, methodsOnly, namePrefix);
        }
        else if( type != null ) {
            addMembers(stdlib.declOf(type), false, methodsOnly, namePrefix);
        }
    }

    /**
     * Get the type that a class reference names, or null if the symbol
     * of an expression is not a class.
     *
     * @param symbol
     */
    public static TypeDecl classDecl(Symbol symbol) {
        if( symbol instanceof Symbol.Builtin b )
            return b.type();
        if( symbol instanceof Symbol.TopLevel tl )
            return tl.type();
        return null;
    }

    /**
     * Add the fields of a record value whose type has no declaration.
     *
     * @param type
     * @param namePrefix
     */
    public void addFields(Type.RecordType type, String namePrefix) {
        for( var entry : type.fields().entrySet() ) {
            var name = entry.getKey();
            if( !name.startsWith(namePrefix) )
                continue;
            var item = new CompletionItem(name);
            item.setKind(CompletionItemKind.Field);
            item.setLabelDetails(typeDetails(entry.getValue()));
            item.setDetail(Labels.label(new Definition.Member(name, entry.getValue()), null));
            if( !addItem(item) )
                return;
        }
    }

    /**
     * A record field or enum constant is static only for an enum, a
     * Java field only if it is declared static.
     */
    private static boolean isStaticField(PropertyDecl property) {
        var owner = property.owner();
        if( owner.kind() == TypeDecl.Kind.ENUM )
            return true;
        var javaClass = owner.javaClass();
        if( javaClass == null )
            return false;
        try {
            return Modifier.isStatic(javaClass.getField(property.name()).getModifiers());
        }
        catch( NoSuchFieldException | SecurityException e ) {
            return false;
        }
    }

    private boolean addItemForProperty(PropertyDecl property, String namePrefix) {
        var name = property.name();
        if( !name.startsWith(namePrefix) )
            return true;
        var definition = new Definition.Property(property);
        var item = new CompletionItem(name);
        if( isNamespace(property) ) {
            item.setKind(CompletionItemKind.Module);
            var labelDetails = new CompletionItemLabelDetails();
            labelDetails.setDescription("namespace");
            item.setLabelDetails(labelDetails);
        }
        else {
            item.setKind(property.getter() != null ? CompletionItemKind.Constant : CompletionItemKind.Field);
            item.setLabelDetails(typeDetails(property.type()));
        }
        item.setDetail(Labels.label(definition, null));
        item.setDocumentation(markdown(Labels.documentation(definition, null)));
        return addItem(item);
    }

    private static boolean isNamespace(PropertyDecl property) {
        return property.type() instanceof Type.ClassType ct && ct.decl().kind() == TypeDecl.Kind.NAMESPACE;
    }

    private boolean addItemForMethod(MethodDecl method, String namePrefix) {
        var name = method.name();
        if( !name.startsWith(namePrefix) )
            return true;
        var definition = new Definition.Method(method);
        var labelDetails = new CompletionItemLabelDetails();
        labelDetails.setDetail("(" + Labels.paramsLabel(method.params()) + ")");
        labelDetails.setDescription(methodDescription(method));
        var item = new CompletionItem(name);
        item.setKind(CompletionItemKind.Function);
        item.setLabelDetails(labelDetails);
        item.setDetail(Labels.label(definition, null));
        item.setDocumentation(markdown(Labels.documentation(definition, null)));
        return addItem(item);
    }

    private static String methodDescription(MethodDecl method) {
        if( hasType(method.returnType()) )
            return method.returnType().display();
        var type = method.owner().javaClass();
        if( type == ProcessDsl.DirectiveDsl.class )
            return "process directive";
        if( type == ProcessDsl.StageDsl.class )
            return "stage directive";
        if( type == OutputDsl.class )
            return "output directive";
        if( type == OutputDsl.IndexDsl.class )
            return "output index directive";
        return null;
    }

    /**
     * Add the names in a scope and its enclosing scopes: the variables
     * (each name once, the innermost first) and the built-in names of
     * the DSL scopes.
     *
     * @param scope
     * @param typeOf the type of a variable, or null if it is not known
     * @param namePrefix
     */
    public void addItemsFromScope(Scope scope, Function<Symbol.Local,Type> typeOf, String namePrefix) {
        var names = new HashSet<String>();
        var dsls = new HashSet<TypeDecl>();
        var members = new HashSet<String>();
        while( scope != null ) {
            if( !addLocalVariables(scope, typeOf, names, namePrefix) )
                return;
            if( !addItemsFromDslScope(scope, dsls, members, namePrefix) )
                return;
            scope = scope.parent();
        }
    }

    private boolean addLocalVariables(Scope scope, Function<Symbol.Local,Type> typeOf, Set<String> names, String namePrefix) {
        for( var variable : scope.variables() ) {
            var name = variable.name();
            // the missing name of an incomplete declaration is empty
            if( name.isEmpty() || !name.startsWith(namePrefix) || !names.add(name) )
                continue;
            var item = new CompletionItem(name);
            item.setKind(CompletionItemKind.Variable);
            item.setLabelDetails(typeDetails(typeOf != null ? typeOf.apply(variable) : null));
            if( !addItem(item) )
                return false;
        }
        return true;
    }

    /**
     * Add the built-in names of a DSL scope. A member that an inner DSL
     * scope already declares with the same signature is added once.
     */
    private boolean addItemsFromDslScope(Scope scope, Set<TypeDecl> dsls, Set<String> members, String namePrefix) {
        for( var method : scope.extraMethods() ) {
            if( members.add(signature(method)) && !addItemForMethod(method, namePrefix) )
                return false;
        }
        var dsl = scope.dsl();
        if( dsl == null || !dsls.add(dsl) )
            return true;
        for( var property : dsl.allProperties() ) {
            if( members.add(property.name()) && !addItemForProperty(property, namePrefix) )
                return false;
        }
        for( var method : dsl.allMethods() ) {
            if( members.add(signature(method)) && !addItemForMethod(method, namePrefix) )
                return false;
        }
        return true;
    }

    private static String signature(MethodDecl method) {
        return method.name() + "(" + Labels.paramsLabel(method.params()) + ")";
    }

    private static CompletionItemLabelDetails typeDetails(Type type) {
        var result = new CompletionItemLabelDetails();
        result.setDescription(type != null ? type.display() : Type.UNKNOWN.display());
        return result;
    }

    static boolean hasType(Type type) {
        return type != null && type != Type.UNKNOWN && type != Type.OBJECT && type != Type.VOID;
    }

    static MarkupContent markdown(String value) {
        return value != null
            ? new MarkupContent(MarkupKind.MARKDOWN, value)
            : null;
    }

}
