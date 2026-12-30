package com.docarchitect.core.scanner.impl.go;

import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.base.AbstractPackageDependencyScanner;
import com.docarchitect.core.util.Technologies;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds dependencies between Go packages, from the imports that start with the path of a module in the project.
 */
public class GoPackageDependencyScanner extends AbstractPackageDependencyScanner {

    private static final String GO_MOD = "go.mod";
    private static final Pattern MODULE = Pattern.compile("^module\\s+\"?([^\\s\"]+)", Pattern.MULTILINE);
    private static final Pattern IMPORT = Pattern.compile(
        "^import\\s*(?:\\(([^)]*)\\)|(?:[\\w.]+\\s+)?([\"`][^\"`]+[\"`]))", Pattern.MULTILINE);
    private static final Pattern IMPORT_PATH = Pattern.compile("^\\s*(?:[\\w.]+\\s+)?[\"`]([^\"`]+)[\"`]", Pattern.MULTILINE);

    @Override
    public String getId() {
        return "go-package-dependencies";
    }

    @Override
    public String getDisplayName() {
        return "Go Package Dependency Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.GO, Technologies.GOLANG);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of("**/*.go");
    }

    @Override
    protected String technology() {
        return "Go";
    }

    @Override
    protected Optional<SourceFile> read(ScanContext context, Path file, String content) {
        Path module = findModule(context, file, List.of(GO_MOD));
        Optional<String> modulePath = modulePath(module);
        if (modulePath.isEmpty()) {
            return Optional.empty();
        }
        String directory = join(module.relativize(file.getParent()));
        String importPath = directory.isEmpty() ? modulePath.get() : modulePath.get() + "/" + directory;
        String packageName = directory.isEmpty()
            ? modulePath.get().substring(modulePath.get().lastIndexOf('/') + 1) : directory;

        Set<String> imports = new TreeSet<>();
        Matcher matcher = IMPORT.matcher(content);
        while (matcher.find()) {
            String declaration = matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
            IMPORT_PATH.matcher(declaration).results().forEach(match -> imports.add(match.group(1)));
        }
        return Optional.of(
            new SourceFile(file, relativePath(context, module), packageName, Set.of(importPath), imports));
    }

    @Override
    protected ImportResolver createResolver(ScanContext context, List<SourceFile> files) {
        return byDeclaredName(files);
    }

    private Optional<String> modulePath(Path module) {
        Path file = module.resolve(GO_MOD);
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        try {
            Matcher matcher = MODULE.matcher(readFileContent(file));
            return matcher.find() ? Optional.of(matcher.group(1)) : Optional.empty();
        } catch (IOException e) {
            log.warn("Could not read {}: {}", file, e.toString());
            return Optional.empty();
        }
    }
}
