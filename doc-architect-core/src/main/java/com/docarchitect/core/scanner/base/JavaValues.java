package com.docarchitect.core.scanner.base;

import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.util.ApiSchemaLookup;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MappingIterator;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.CallableDeclaration;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.BinaryExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.nodeTypes.NodeWithAnnotations;
import com.github.javaparser.ast.type.Type;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds the text behind Java expressions and the types of variables.
 *
 * <p>Follows constants, also those of other classes, and Spring's {@code ${...}} placeholders, which are looked up in the
 * {@code application} file of the module. Text that is only known at runtime becomes {@code ${expression}}.</p>
 */
public final class JavaValues {

    private static final Logger log = LoggerFactory.getLogger(JavaValues.class);

    private static final Pattern CONSTANT = Pattern.compile("\\bString\\s+([A-Z][A-Z0-9_]*)\\s*=\\s*\"([^\"\\n]*)\"\\s*;");
    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{([^${}:]+)(?::([^{}]*))?}");
    private static final Pattern SETTINGS_CLASS = Pattern.compile("@ConfigurationProperties\\s*\\(\\s*(?:(?:prefix|value)\\s*=\\s*)?\"([^\"]+)\""
        + "[^{;]*?\\b(?:class|record)\\s+(\\w+)");
    private static final Pattern GETTER = Pattern.compile("get(?=[A-Z])");
    private static final List<String> SETTING_FILES = List.of("application.properties", "application.yml", "application.yaml",
        "bootstrap.properties", "bootstrap.yml", "bootstrap.yaml");
    private static final String RESOURCES = "src/main/resources";
    private static final int MAX_STEPS = 8;

    private record Constant(Path file, String value) {}

    private final ScanContext context;
    private final List<Path> files;
    private final Map<Path, Map<String, String>> settings = new HashMap<>();
    private Map<String, List<Constant>> constants;
    private final Map<String, List<Constant>> settingPrefixes = new HashMap<>();

    /**
     * Creates a resolver for one scan.
     *
     * @param context scan context
     * @param files all Java files of the project
     */
    public JavaValues(ScanContext context, List<Path> files) {
        this.context = context;
        this.files = files;
    }

    /**
     * Returns whether a text is only known at runtime.
     *
     * @param text result of {@link #text(Expression, Path)}
     * @return true if at least a part of it isn't known
     */
    public static boolean isUnknown(String text) {
        return text.contains("${");
    }

    /**
     * Returns the texts of an expression, which can be an array.
     *
     * @param expression string expression or array of them
     * @param file file with the expression
     * @return one text for each element
     */
    public List<String> texts(Expression expression, Path file) {
        if (expression.isArrayInitializerExpr()) {
            return expression.asArrayInitializerExpr().getValues().stream()
                .flatMap(value -> texts(value, file).stream()).toList();
        }
        return List.of(text(expression, file));
    }

    /**
     * Returns the text of an expression.
     *
     * @param expression string expression
     * @param file file with the expression
     * @return the text, with {@code ${...}} for parts that are only known at runtime
     */
    public String text(Expression expression, Path file) {
        return text(expression, file, 0);
    }

    private String text(Expression expression, Path file, int step) {
        if (step > MAX_STEPS) {
            return unknown(expression);
        }
        if (expression.isStringLiteralExpr()) {
            return fillPlaceholders(expression.asStringLiteralExpr().asString(), file);
        }
        if (expression.isTextBlockLiteralExpr()) {
            return fillPlaceholders(expression.asTextBlockLiteralExpr().asString(), file);
        }
        if (expression.isEnclosedExpr()) {
            return text(expression.asEnclosedExpr().getInner(), file, step + 1);
        }
        if (expression.isBinaryExpr() && expression.asBinaryExpr().getOperator() == BinaryExpr.Operator.PLUS) {
            return text(expression.asBinaryExpr().getLeft(), file, step + 1)
                + text(expression.asBinaryExpr().getRight(), file, step + 1);
        }
        if (expression.isFieldAccessExpr() && !expression.asFieldAccessExpr().getScope().isThisExpr()) {
            String owner = expression.asFieldAccessExpr().getScope().toString();
            return constant(owner.substring(owner.lastIndexOf('.') + 1) + "." + expression.asFieldAccessExpr().getNameAsString(), file)
                .orElseGet(() -> unknown(expression));
        }
        if (expression.isNameExpr() || expression.isFieldAccessExpr()) {
            String name = expression.isNameExpr() ? expression.asNameExpr().getNameAsString()
                : expression.asFieldAccessExpr().getNameAsString();
            return variable(expression, name).flatMap(node -> value(node, file, step + 1))
                .or(() -> constant(name, file))
                .orElseGet(() -> unknown(expression));
        }
        if (expression.isMethodCallExpr() && expression.asMethodCallExpr().getArguments().isEmpty()) {
            return setting(expression.asMethodCallExpr(), file).orElseGet(() -> unknown(expression));
        }
        return unknown(expression);
    }

    /** Reads {@code properties.ordersTopic()} from the settings if the object holds them. */
    private Optional<String> setting(MethodCallExpr call, Path file) {
        String name = GETTER.matcher(call.getNameAsString()).replaceFirst("");
        return call.getScope().flatMap(JavaValues::type)
            .flatMap(type -> closest(settingPrefixes(), type, file))
            .map(prefix -> settings(file).get(normalize(prefix.value() + "." + name)))
            .map(value -> fillPlaceholders(value, file));
    }

    /** Spring ignores case and hyphens in the names of settings. */
    private static String normalize(String setting) {
        return setting.toLowerCase(Locale.ROOT).replaceAll("[-_]", "");
    }

    private static String unknown(Expression expression) {
        return "${" + expression.toString().replaceAll("[{}\\s]+", " ").strip() + "}";
    }

    private Optional<String> value(Node node, Path file, int step) {
        if (node instanceof VariableDeclarator variable && variable.getInitializer().isPresent()) {
            return Optional.of(text(variable.getInitializer().get(), file, step));
        }
        NodeWithAnnotations<?> annotated = node instanceof Parameter parameter ? parameter
            : node.getParentNode().filter(NodeWithAnnotations.class::isInstance).map(parent -> (NodeWithAnnotations<?>) parent).orElse(null);
        Optional<String> injected = annotated == null ? Optional.empty() : annotated.getAnnotationByName("Value")
            .flatMap(annotation -> member(annotation, "value")).map(value -> text(value, file, step));
        if (injected.isPresent() || !(node instanceof VariableDeclarator field)) {
            return injected;
        }
        // A field without a value can get one in the constructor, usually from a parameter with the same name
        return node.findAncestor(ClassOrInterfaceDeclaration.class).stream()
            .flatMap(type -> type.getConstructors().stream()).flatMap(constructor -> constructor.getParameters().stream())
            .filter(parameter -> parameter.getNameAsString().equals(field.getNameAsString()))
            .flatMap(parameter -> value(parameter, file, step + 1).stream()).findFirst();
    }

    /**
     * Returns a member of an annotation.
     *
     * @param annotation the annotation
     * @param names names of the member, in order of preference; {@code value} also stands for an unnamed member
     * @return expression of the first member that is present
     */
    public static Optional<Expression> member(AnnotationExpr annotation, String... names) {
        for (String name : names) {
            if (annotation.isSingleMemberAnnotationExpr() && name.equals("value")) {
                return Optional.of(annotation.asSingleMemberAnnotationExpr().getMemberValue());
            }
            Optional<Expression> member = annotation.toNormalAnnotationExpr().flatMap(normal -> normal.getPairs().stream()
                .filter(pair -> pair.getNameAsString().equals(name)).map(pair -> pair.getValue()).findFirst());
            if (member.isPresent()) {
                return member;
            }
        }
        return Optional.empty();
    }

    /**
     * Finds the declaration of a variable, parameter or field.
     *
     * @param from node that uses the variable
     * @param name name of the variable
     * @return a {@link VariableDeclarator} or {@link Parameter}
     */
    public static Optional<Node> variable(Node from, String name) {
        for (Optional<Node> parent = from.getParentNode(); parent.isPresent(); parent = parent.get().getParentNode()) {
            Node node = parent.get();
            if (node instanceof CallableDeclaration<?> callable) {
                Optional<Node> local = callable.findFirst(VariableDeclarator.class,
                    variable -> variable.getNameAsString().equals(name)).map(Node.class::cast)
                    .or(() -> callable.getParameterByName(name));
                if (local.isPresent()) {
                    return local;
                }
            } else if (node instanceof ClassOrInterfaceDeclaration type) {
                Optional<Node> field = type.getFields().stream().flatMap(declaration -> declaration.getVariables().stream())
                    .filter(variable -> variable.getNameAsString().equals(name)).map(Node.class::cast).findFirst();
                if (field.isPresent()) {
                    return field;
                }
            } else if (node instanceof com.github.javaparser.ast.body.RecordDeclaration type) {
                Optional<Node> component = type.getParameterByName(name).map(Node.class::cast);
                if (component.isPresent()) {
                    return component;
                }
            }
        }
        return Optional.empty();
    }

    /**
     * Returns the type of an expression, as far as the file declares it.
     *
     * @param expression a variable, field or constructor call
     * @return the type as it is written in the code
     */
    public static Optional<String> type(Expression expression) {
        if (expression.isObjectCreationExpr()) {
            return Optional.of(expression.asObjectCreationExpr().getType().asString());
        }
        if (expression.isStringLiteralExpr()) {
            return Optional.of("String");
        }
        if (expression.isCastExpr()) {
            return Optional.of(expression.asCastExpr().getType().asString());
        }
        String name = expression.isNameExpr() ? expression.asNameExpr().getNameAsString()
            : expression.isFieldAccessExpr() && expression.asFieldAccessExpr().getScope().isThisExpr()
                ? expression.asFieldAccessExpr().getNameAsString() : null;
        if (name == null) {
            return Optional.empty();
        }
        Optional<Node> declaration = variable(expression, name);
        if (declaration.isPresent() && declaration.get() instanceof VariableDeclarator variable && variable.getType().isVarType()) {
            return variable.getInitializer().filter(value -> !value.isNameExpr()).flatMap(JavaValues::type);
        }
        return declaration.map(node -> node instanceof Parameter parameter ? parameter.getType() : ((VariableDeclarator) node).getType())
            .filter(type -> !type.isUnknownType()).map(Type::asString);
    }

    private Optional<String> constant(String name, Path file) {
        return closest(constants(), name, file).map(constant -> fillPlaceholders(constant.value(), file));
    }

    /** Services can declare the same name with different values, so the one closest to the file counts. */
    private Optional<Constant> closest(Map<String, List<Constant>> candidates, String name, Path file) {
        String from = path(file);
        return candidates.getOrDefault(name, List.of()).stream()
            .max(Comparator.comparingInt(constant -> ApiSchemaLookup.commonSegments(path(constant.file()), from)));
    }

    private Map<String, List<Constant>> constants() {
        if (constants == null) {
            constants = readConstants();
        }
        return constants;
    }

    private Map<String, List<Constant>> settingPrefixes() {
        constants(); // Reads both
        return settingPrefixes;
    }

    private String path(Path file) {
        return AbstractPackageDependencyScanner.relativePath(context, file);
    }

    /** Names constants after their file, with and without the class, because an import can leave out the class. */
    private Map<String, List<Constant>> readConstants() {
        Map<String, List<Constant>> result = new HashMap<>();
        for (Path file : files) {
            try {
                String content = Files.readString(file);
                Matcher holder = SETTINGS_CLASS.matcher(content);
                while (holder.find()) {
                    settingPrefixes.computeIfAbsent(holder.group(2), key -> new ArrayList<>()).add(new Constant(file, holder.group(1)));
                }
                Matcher matcher = CONSTANT.matcher(content);
                String owner = file.getFileName().toString().replaceFirst("\\.java$", "");
                while (matcher.find()) {
                    Constant constant = new Constant(file, matcher.group(2));
                    result.computeIfAbsent(owner + "." + matcher.group(1), key -> new ArrayList<>()).add(constant);
                    if (owner.matches(".*(?:Topic|Queue|Constant|Exchange|Config).*")) {
                        result.computeIfAbsent(matcher.group(1), key -> new ArrayList<>()).add(constant);
                    }
                }
            } catch (IOException e) {
                log.debug("Could not read constants from {}: {}", file, e.toString());
            }
        }
        return result;
    }

    private String fillPlaceholders(String text, Path file) {
        String result = text;
        for (int step = 0; step < MAX_STEPS && result.contains("${"); step++) {
            String next = PLACEHOLDER.matcher(result).replaceAll(match -> {
                String value = settings(file).get(normalize(match.group(1).strip()));
                return Matcher.quoteReplacement(value != null ? value : match.group(2) != null ? match.group(2) : match.group());
            });
            if (next.equals(result)) {
                break;
            }
            result = next;
        }
        return result.startsWith("#{") ? "$" + result.substring(1) : result;
    }

    private Map<String, String> settings(Path file) {
        for (Path directory : AbstractPackageDependencyScanner.directoriesAbove(context, file)) {
            Path resources = directory.resolve(RESOURCES);
            if (Files.isDirectory(resources)) {
                return settings.computeIfAbsent(resources, JavaValues::readSettings);
            }
        }
        return Map.of();
    }

    private static Map<String, String> readSettings(Path resources) {
        Map<String, String> result = new HashMap<>();
        for (String name : SETTING_FILES) {
            Path file = resources.resolve(name);
            if (Files.isRegularFile(file)) {
                try (Reader reader = Files.newBufferedReader(file)) {
                    if (name.endsWith(".properties")) {
                        Properties properties = new Properties();
                        properties.load(reader);
                        properties.stringPropertyNames().forEach(key -> result.putIfAbsent(normalize(key), properties.getProperty(key).strip()));
                    } else {
                        // Other documents in the file are for profiles, so the first value counts
                        try (MappingIterator<JsonNode> documents = new ObjectMapper(new YAMLFactory()).readerFor(JsonNode.class).readValues(reader)) {
                            documents.readAll().forEach(document -> flatten("", document, result));
                        }
                    }
                } catch (IOException | IllegalArgumentException e) {
                    log.debug("Could not read settings from {}: {}", file, e.toString());
                }
            }
        }
        return result;
    }

    private static void flatten(String prefix, JsonNode node, Map<String, String> result) {
        if (node.isObject()) {
            node.properties().forEach(entry ->
                flatten(prefix.isEmpty() ? entry.getKey() : prefix + "." + entry.getKey(), entry.getValue(), result));
        } else if (node.isValueNode() && !node.isNull()) {
            result.putIfAbsent(normalize(prefix), node.asText());
        }
    }
}
