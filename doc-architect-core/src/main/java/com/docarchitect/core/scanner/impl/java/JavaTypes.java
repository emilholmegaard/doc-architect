package com.docarchitect.core.scanner.impl.java;

import com.docarchitect.core.model.DataEntity;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.NormalAnnotationExpr;
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr;
import com.github.javaparser.ast.nodeTypes.NodeWithAnnotations;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Classes of a project by name, to see what is inside the objects that an entity or document has in its fields.
 *
 * <p>A class is in the file with its name, so only the files that are needed are parsed.</p>
 */
final class JavaTypes {

    private static final int MAX_DEPTH = 4;
    private static final Pattern WRAPPED = Pattern.compile("^(?:List|Set|Collection|Optional|Iterable|ArrayList|HashSet|SortedSet|Map<\\s*\\w+\\s*,)\\s*<?\\s*(\\w+)>$|^(\\w+)$");
    private static final Pattern TEXT = Pattern.compile("\"([^\"]*)\"");
    private static final Set<String> STORED = Set.of("Entity", "Document");

    private final Map<String, List<Path>> files = new HashMap<>();
    private final Map<Path, Optional<CompilationUnit>> parsed = new HashMap<>();
    private final Function<Path, Optional<CompilationUnit>> parser;

    /**
     * Creates an index of files.
     *
     * @param javaFiles all Java files
     * @param parser parses one file
     */
    JavaTypes(List<Path> javaFiles, Function<Path, Optional<CompilationUnit>> parser) {
        this.parser = parser;
        javaFiles.forEach(file -> files.computeIfAbsent(file.getFileName().toString().replaceFirst("\\.java$", ""), name -> new ArrayList<>()).add(file));
    }

    /**
     * Returns the fields of the class in a field.
     *
     * @param type type as written, such as {@code List<OrderLine>}
     * @param near file that uses it, because several services can have a class with the same name
     * @param condition which classes to look into
     * @param reader makes a field
     * @return fields, or none for other types
     */
    List<DataEntity.Field> inside(String type, Path near, Predicate<ClassOrInterfaceDeclaration> condition, Function<FieldDeclaration, DataEntity.Field> reader) {
        return inside(type, near, condition, reader, 0);
    }

    private List<DataEntity.Field> inside(String type, Path near, Predicate<ClassOrInterfaceDeclaration> condition,
                                          Function<FieldDeclaration, DataEntity.Field> reader, int depth) {
        Matcher name = WRAPPED.matcher(type.strip());
        if (depth >= MAX_DEPTH || !name.matches()) {
            return List.of();
        }
        String simple = name.group(1) != null ? name.group(1) : name.group(2);
        Path file = files.getOrDefault(simple, List.of()).stream().max(Comparator.comparingInt(path -> shared(path, near))).orElse(null);
        if (file == null) {
            return List.of();
        }
        return parsed.computeIfAbsent(file, parser).flatMap(unit -> unit.findFirst(ClassOrInterfaceDeclaration.class, declaration -> declaration.getNameAsString().equals(simple)))
            .filter(declaration -> !declaration.isInterface() && STORED.stream().noneMatch(declaration::isAnnotationPresent)).filter(condition)
            .map(declaration -> declaration.getFields().stream().filter(JavaTypes::isStored).map(field -> {
                DataEntity.Field read = reader.apply(field);
                return new DataEntity.Field(read.name(), read.dataType(), read.nullable(), read.description(),
                    inside(field.getElementType().asString(), file, condition, reader, depth + 1));
            }).toList()).orElse(List.of());
    }

    private static int shared(Path one, Path other) {
        int folders = 0;
        while (folders < Math.min(one.getNameCount(), other.getNameCount()) && one.getName(folders).equals(other.getName(folders))) {
            folders++;
        }
        return folders;
    }

    /**
     * Checks if a field is saved.
     *
     * @param field field of a class
     * @return false for constants and fields that are marked as transient
     */
    static boolean isStored(FieldDeclaration field) {
        return !field.isStatic() && !field.isTransient() && !field.isAnnotationPresent("Transient");
    }

    /**
     * Returns an attribute of an annotation.
     *
     * @param node class or field
     * @param annotation simple name
     * @param attribute name, where "value" is also the one without a name
     * @return the value as written
     */
    static Optional<Expression> attribute(NodeWithAnnotations<?> node, String annotation, String attribute) {
        return node.getAnnotationByName(annotation).flatMap(found -> attribute(found, attribute));
    }

    private static Optional<Expression> attribute(AnnotationExpr annotation, String attribute) {
        if (annotation instanceof SingleMemberAnnotationExpr single && attribute.equals("value")) {
            return Optional.of(single.getMemberValue());
        }
        return annotation instanceof NormalAnnotationExpr normal ? normal.getPairs().stream().filter(pair -> pair.getNameAsString().equals(attribute))
            .map(pair -> pair.getValue()).findFirst() : Optional.empty();
    }

    /**
     * Returns an attribute that is only a string.
     *
     * @param node class or field
     * @param annotation simple name
     * @param attribute name
     * @return the text
     */
    static Optional<String> text(NodeWithAnnotations<?> node, String annotation, String attribute) {
        return attribute(node, annotation, attribute).filter(Expression::isStringLiteralExpr).map(value -> value.asStringLiteralExpr().asString().replaceAll("[`\\[\\]\"]", ""))
            .filter(text -> !text.isBlank());
    }

    /**
     * Checks an attribute that is true or false.
     *
     * @param node class or field
     * @param annotation simple name
     * @param attribute name
     * @return whether it is true
     */
    static boolean isTrue(NodeWithAnnotations<?> node, String annotation, String attribute) {
        return attribute(node, annotation, attribute).filter(value -> value.toString().equals("true")).isPresent();
    }

    /**
     * Reads the indexes that annotations of a class describe.
     *
     * @param type entity or document
     * @return indexes of JPA and Spring Data MongoDB
     */
    static List<DataEntity.Index> indexes(ClassOrInterfaceDeclaration type) {
        List<DataEntity.Index> indexes = new ArrayList<>();
        type.getAnnotations().stream().flatMap(annotation -> annotation.findAll(AnnotationExpr.class).stream()).forEach(annotation -> {
            boolean isUnique = attribute(annotation, "unique").filter(value -> value.toString().equals("true")).isPresent();
            switch (annotation.getNameAsString()) {
                case "Index" -> attribute(annotation, "columnList").ifPresent(columns -> add(indexes, texts(columns).stream()
                    .flatMap(text -> Pattern.compile(",").splitAsStream(text)).map(column -> column.strip().split("\\s")[0]).toList(), isUnique));
                case "UniqueConstraint" -> attribute(annotation, "columnNames").ifPresent(columns -> add(indexes, texts(columns), true));
                case "CompoundIndex" -> attribute(annotation, "def").ifPresent(definition -> add(indexes, Pattern.compile("['\"]?([\\w.]+)\\\\?['\"]?\\s*:")
                    .matcher(definition.toString()).results().map(name -> name.group(1)).toList(), isUnique));
                default -> { }
            }
        });
        return indexes;
    }

    private static void add(List<DataEntity.Index> indexes, List<String> fields, boolean unique) {
        if (!fields.isEmpty()) {
            indexes.add(new DataEntity.Index(fields, unique));
        }
    }

    private static List<String> texts(Expression value) {
        return TEXT.matcher(value.toString()).results().map(text -> text.group(1)).filter(text -> !text.isBlank()).toList();
    }
}
