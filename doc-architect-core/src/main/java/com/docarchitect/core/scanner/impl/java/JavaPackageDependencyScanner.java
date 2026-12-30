package com.docarchitect.core.scanner.impl.java;

import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.base.AbstractPackageDependencyScanner;
import com.docarchitect.core.util.Technologies;
import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.type.ClassOrInterfaceType;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds dependencies between Java packages, from imports and from classes that are used with their full name.
 *
 * <p>For example, a class in {@code shop.web} that imports {@code shop.data.OrderRepository} gives a dependency from
 * {@code shop.web} to {@code shop.data}.</p>
 */
public class JavaPackageDependencyScanner extends AbstractPackageDependencyScanner {

    private static final Pattern PACKAGE = Pattern.compile("^\\s*package\\s+([\\w.]+)\\s*;", Pattern.MULTILINE);
    private static final Pattern IMPORT =
        Pattern.compile("^\\s*import\\s+(?:static\\s+)?([\\w.]*\\w)(?:\\.\\*)?\\s*;", Pattern.MULTILINE);

    private final JavaParser parser = new JavaParser(
        new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE));

    @Override
    public String getId() {
        return "java-package-dependencies";
    }

    @Override
    public String getDisplayName() {
        return "Java Package Dependency Scanner";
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
    protected String technology() {
        return "Java";
    }

    @Override
    protected Optional<SourceFile> read(ScanContext context, Path file, String content) {
        String module = module(relativePath(context, file));
        ParseResult<CompilationUnit> parsed = parser.parse(content);
        if (!parsed.isSuccessful() || parsed.getResult().isEmpty()) {
            return readBrokenFile(file, module, content);
        }
        CompilationUnit unit = parsed.getResult().get();
        if (unit.getPackageDeclaration().isEmpty()) {
            return Optional.empty();
        }
        String packageName = unit.getPackageDeclaration().get().getNameAsString();

        Set<String> declares = new TreeSet<>();
        unit.getTypes().forEach(type -> declares.add(packageName + "." + type.getNameAsString()));

        Set<String> imports = new TreeSet<>();
        unit.getImports().forEach(declaration -> imports.add(declaration.getNameAsString()));
        unit.findAll(ClassOrInterfaceType.class).stream()
            .filter(type -> type.getScope().isPresent())
            .forEach(type -> imports.add(type.getNameWithScope()));
        unit.findAll(FieldAccessExpr.class).forEach(expression -> qualifiedName(expression).ifPresent(imports::add));

        return Optional.of(new SourceFile(file, module, packageName, declares, imports));
    }

    /** Reads the package and imports of a file with a syntax error, so its dependencies don't disappear. */
    private static Optional<SourceFile> readBrokenFile(Path file, String module, String content) {
        Matcher packageDeclaration = PACKAGE.matcher(content);
        if (!packageDeclaration.find()) {
            return Optional.empty();
        }
        String packageName = packageDeclaration.group(1);
        String typeName = file.getFileName().toString().replaceFirst("\\.java$", "");
        Set<String> imports = new TreeSet<>();
        IMPORT.matcher(content).results().forEach(match -> imports.add(match.group(1)));
        return Optional.of(new SourceFile(file, module, packageName, Set.of(packageName + "." + typeName), imports));
    }

    @Override
    protected ImportResolver createResolver(ScanContext context, List<SourceFile> files) {
        return byDeclaredName(files);
    }

    private static String module(String path) {
        int sources = path.startsWith("src/") ? 0 : path.indexOf("/src/");
        return sources < 0 ? "" : path.substring(0, sources);
    }

    private static Optional<String> qualifiedName(Expression expression) {
        if (expression.isNameExpr()) {
            return Optional.of(expression.asNameExpr().getNameAsString());
        }
        return expression.isFieldAccessExpr()
            ? qualifiedName(expression.asFieldAccessExpr().getScope())
                .map(scope -> scope + "." + expression.asFieldAccessExpr().getNameAsString())
            : Optional.empty();
    }
}
