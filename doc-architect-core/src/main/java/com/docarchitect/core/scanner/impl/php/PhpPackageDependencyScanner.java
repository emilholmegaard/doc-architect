package com.docarchitect.core.scanner.impl.php;

import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.base.AbstractPackageDependencyScanner;
import com.docarchitect.core.util.Technologies;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Finds dependencies between the directories of a PHP project, from {@code use} statements and fully qualified names.
 *
 * <p>Classes are found by their declared names, so the directories don't have to follow PSR-4.</p>
 */
public class PhpPackageDependencyScanner extends AbstractPackageDependencyScanner {

    private static final Pattern IGNORED = Pattern.compile("(^|.*/)vendor/.*");
    private static final Pattern NAMESPACE = Pattern.compile("^\\s*namespace\\s+([\\w\\\\]+)\\s*[;{]", Pattern.MULTILINE);
    private static final Pattern TYPE = Pattern.compile(
        "^\\s*(?:(?:abstract|final|readonly)\\s+)*(?:class|interface|trait|enum)\\s+(\\w+)", Pattern.MULTILINE);
    /** Imports are at the start of a line. Traits inside a class are indented, and have short names. */
    private static final Pattern USE = Pattern.compile(
        "^use\\s+(?:function\\s+|const\\s+)?\\\\?([\\w\\\\]+?)(?:\\\\?\\{([^}]*)}|\\s+as\\s+\\w+)?\\s*;", Pattern.MULTILINE);
    private static final Pattern QUALIFIED = Pattern.compile("(?<![\\w\\\\'\"])\\\\((?:\\w+\\\\)+\\w+)");

    @Override
    public String getId() {
        return "php-package-dependencies";
    }

    @Override
    public String getDisplayName() {
        return "PHP Package Dependency Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.PHP);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of("**/*.php");
    }

    @Override
    public boolean appliesTo(ScanContext context) {
        return hasAnyFiles(context, "**/*.php");
    }

    @Override
    protected String technology() {
        return "PHP";
    }

    @Override
    protected Optional<SourceFile> read(ScanContext context, Path file, String content) {
        if (IGNORED.matcher(relativePath(context, file)).matches()) {
            return Optional.empty();
        }
        String code = PhpArray.withoutComments(content);
        String namespace = NAMESPACE.matcher(code).results().map(match -> match.group(1) + "\\").findFirst().orElse("");
        Set<String> declares = TYPE.matcher(code).results().map(match -> dotted(namespace + match.group(1)))
            .collect(Collectors.toCollection(TreeSet::new));

        Set<String> imports = new TreeSet<>();
        USE.matcher(code).results().forEach(match -> {
            if (match.group(2) == null) {
                imports.add(dotted(match.group(1)));
                return;
            }
            for (String name : match.group(2).split(",")) {
                if (!name.isBlank()) {
                    imports.add(dotted(match.group(1) + "\\" + name.strip().split("\\s+")[0]));
                }
            }
        });
        QUALIFIED.matcher(code).results().forEach(match -> imports.add(dotted(match.group(1))));

        Path module = findModule(context, file, List.of("composer.json"));
        int depth = module.relativize(file).getNameCount() - 1;
        return Optional.of(
            new SourceFile(file, relativePath(context, module), packageOf(module, file, depth, 0), declares, imports));
    }

    private static String dotted(String name) {
        return name.replace('\\', '.');
    }

    @Override
    protected ImportResolver createResolver(ScanContext context, List<SourceFile> files) {
        return byDeclaredName(files);
    }
}
