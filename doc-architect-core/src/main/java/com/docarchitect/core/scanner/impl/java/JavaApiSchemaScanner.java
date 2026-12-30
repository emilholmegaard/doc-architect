package com.docarchitect.core.scanner.impl.java;

import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.scanner.base.AbstractApiSchemaScanner;
import com.docarchitect.core.util.Technologies;
import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.EnumDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.RecordDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.nodeTypes.NodeWithAnnotations;
import com.github.javaparser.ast.nodeTypes.NodeWithSimpleName;
import com.github.javaparser.ast.type.Type;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Reads the fields of Java classes, records and enums that REST endpoints use.
 *
 * <p>Follows Jackson's {@code @JsonProperty} and {@code @JsonIgnore}. Primitive fields and fields with a constraint
 * such as {@code @NotNull} are required.</p>
 */
public class JavaApiSchemaScanner extends AbstractApiSchemaScanner {

    private static final Pattern DECLARATION = Pattern.compile("\\b(?:class|record|enum)\\s+([A-Z]\\w*)");
    private static final Set<String> REQUIRED = Set.of("NotNull", "NotBlank", "NotEmpty", "NonNull", "Nonnull");

    private final JavaParser parser = new JavaParser(
        new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE));

    @Override
    public String getId() {
        return "java-api-schemas";
    }

    @Override
    public String getDisplayName() {
        return "Java API Schema Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.JAVA);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of("**/*.java");
    }

    @Override
    protected Pattern declarationPattern() {
        return DECLARATION;
    }

    @Override
    protected List<DeclaredType> parse(String content) {
        Optional<CompilationUnit> unit = parser.parse(content).getResult();
        List<DeclaredType> types = new ArrayList<>();
        unit.ifPresent(result -> result.findAll(TypeDeclaration.class).forEach(type -> types.add(read(type))));
        return types;
    }

    private static DeclaredType read(TypeDeclaration<?> type) {
        List<String> superTypes = new ArrayList<>();
        List<DataEntity.Field> fields = new ArrayList<>();
        List<String> values = new ArrayList<>();
        if (type instanceof ClassOrInterfaceDeclaration declaration) {
            declaration.getExtendedTypes().forEach(superType -> superTypes.add(superType.getNameAsString()));
        }
        if (type instanceof RecordDeclaration declaration) {
            declaration.getParameters().forEach(parameter ->
                addField(fields, parameter, parameter, parameter.getType()));
        }
        if (type instanceof EnumDeclaration declaration) {
            declaration.getEntries().forEach(entry -> values.add(jsonName(entry, entry.getNameAsString())));
        } else {
            for (FieldDeclaration field : type.getFields()) {
                if (!field.isStatic() && !field.isTransient()) {
                    field.getVariables().forEach(variable -> addField(fields, field, variable, variable.getType()));
                }
            }
        }
        return new DeclaredType(type.getNameAsString(), superTypes, fields, values);
    }

    private static void addField(
        List<DataEntity.Field> fields, NodeWithAnnotations<?> annotations, NodeWithSimpleName<?> name, Type type
    ) {
        if (annotations.isAnnotationPresent("JsonIgnore")) {
            return;
        }
        boolean isRequired = type.isPrimitiveType() || annotations.getAnnotations().stream()
            .anyMatch(annotation -> REQUIRED.contains(annotation.getName().getIdentifier()));
        fields.add(new DataEntity.Field(jsonName(annotations, name.getNameAsString()), type.asString(), !isRequired, null));
    }

    private static String jsonName(NodeWithAnnotations<?> node, String defaultName) {
        return node.getAnnotationByName("JsonProperty")
            .flatMap(annotation -> annotation.isSingleMemberAnnotationExpr()
                ? Optional.of(annotation.asSingleMemberAnnotationExpr().getMemberValue())
                : annotation.toNormalAnnotationExpr().flatMap(normal -> normal.getPairs().stream()
                    .filter(pair -> pair.getNameAsString().equals("value")).map(pair -> pair.getValue()).findFirst()))
            .filter(value -> value.isStringLiteralExpr())
            .map(value -> value.asStringLiteralExpr().asString())
            .filter(value -> !value.isEmpty())
            .orElse(defaultName);
    }
}
