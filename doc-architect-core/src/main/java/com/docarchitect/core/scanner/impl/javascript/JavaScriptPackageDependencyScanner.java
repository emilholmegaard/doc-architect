package com.docarchitect.core.scanner.impl.javascript;

import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.base.AbstractPackageDependencyScanner;
import com.docarchitect.core.util.Technologies;
import com.fasterxml.jackson.core.json.JsonReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Finds dependencies between the directories of JavaScript and TypeScript projects.
 *
 * <p>Reads {@code import}, {@code export ... from}, {@code require} and dynamic imports, also in Vue and Svelte
 * components. Path aliases come from {@code tsconfig.json} or {@code jsconfig.json}. Files directly in the source
 * root count as packages of their own.</p>
 */
public class JavaScriptPackageDependencyScanner extends AbstractPackageDependencyScanner {

    private static final List<String> EXTENSIONS =
        List.of("ts", "tsx", "js", "jsx", "mts", "cts", "mjs", "cjs", "vue", "svelte");
    private static final Pattern COMMENT_LINE = Pattern.compile("^\\s*(?://|\\*|/\\*).*$", Pattern.MULTILINE);
    private static final Pattern IMPORT = Pattern.compile(
        "^\\s*(?:import|export)\\b[^;'\"]*?\\bfrom\\s*['\"]([^'\"]+)['\"]"
            + "|^\\s*import\\s*['\"]([^'\"]+)['\"]"
            + "|\\b(?:require|import)\\s*\\(\\s*['\"]([^'\"]+)['\"]\\s*\\)", Pattern.MULTILINE);

    private final JsonMapper jsonMapper = JsonMapper.builder()
        .enable(JsonReadFeature.ALLOW_JAVA_COMMENTS, JsonReadFeature.ALLOW_TRAILING_COMMA)
        .build();

    /** An alias such as {@code @/*} and the path it stands for. */
    private record Alias(String prefix, String suffix, Path target) {}

    @Override
    public String getId() {
        return "javascript-package-dependencies";
    }

    @Override
    public String getDisplayName() {
        return "JavaScript/TypeScript Package Dependency Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.JAVASCRIPT, Technologies.TYPESCRIPT);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of("**/*.{" + String.join(",", EXTENSIONS) + "}");
    }

    @Override
    protected String technology() {
        return "JavaScript";
    }

    @Override
    protected Optional<SourceFile> read(ScanContext context, Path file, String content) {
        String fileName = file.getFileName().toString();
        if (fileName.contains(".min.") || fileName.endsWith(".d.ts")) {
            return Optional.empty();
        }
        Set<String> imports = new TreeSet<>();
        IMPORT.matcher(COMMENT_LINE.matcher(content).replaceAll("")).results().forEach(match -> {
            for (int group = 1; group <= match.groupCount(); group++) {
                if (match.group(group) != null) {
                    imports.add(match.group(group));
                }
            }
        });
        Path module = findModule(context, file, List.of("package.json"));
        Path src = module.resolve("src");
        int depth = (file.startsWith(src) ? src : module).relativize(file).getNameCount() - 1;
        return Optional.of(new SourceFile(
            file, relativePath(context, module), packageOf(module, file, depth, 0), List.of(), imports));
    }

    @Override
    protected ImportResolver createResolver(ScanContext context, List<SourceFile> files) {
        Map<Path, String> packages = new HashMap<>();
        files.forEach(file -> packages.put(file.path().normalize(), file.packageId()));
        Map<Path, List<Alias>> aliases = new HashMap<>();
        return (source, name) -> {
            Path directory = source.path().getParent();
            if (name.startsWith(".")) {
                return find(packages, directory.resolve(name));
            }
            return directoriesAbove(context, source.path()).stream()
                .flatMap(parent -> aliases.computeIfAbsent(parent, this::readAliases).stream())
                .filter(alias -> name.startsWith(alias.prefix()) && name.endsWith(alias.suffix())
                    && name.length() >= alias.prefix().length() + alias.suffix().length())
                .flatMap(alias -> find(packages, alias.target().resolve(
                    name.substring(alias.prefix().length(), name.length() - alias.suffix().length()))).stream())
                .findFirst();
        };
    }

    private static Optional<String> find(Map<Path, String> packages, Path target) {
        Path path = target.normalize();
        List<Path> candidates = new ArrayList<>(List.of(path));
        if (path.getFileName() != null) {
            String fileName = path.getFileName().toString();
            // TypeScript files are imported with the extension of the compiled file
            String stem = fileName.replaceFirst("\\.([cm]?)jsx?$", "");
            EXTENSIONS.forEach(extension -> candidates.add(path.resolveSibling(fileName + "." + extension)));
            EXTENSIONS.forEach(extension -> candidates.add(path.resolveSibling(stem + "." + extension)));
        }
        EXTENSIONS.forEach(extension -> candidates.add(path.resolve("index." + extension)));
        return candidates.stream().map(packages::get).filter(Objects::nonNull).findFirst();
    }

    private List<Alias> readAliases(Path directory) {
        List<Alias> aliases = new ArrayList<>();
        // Projects often have several files, for example tsconfig.app.json for the browser code
        try (DirectoryStream<Path> configurations = Files.newDirectoryStream(directory, "{ts,js}config*.json")) {
            List<Path> sorted = new ArrayList<>();
            configurations.forEach(sorted::add);
            sorted.sort(null);
            for (Path configuration : sorted) {
                readAliases(configuration, aliases);
            }
        } catch (IOException e) {
            log.warn("Could not read path aliases in {}: {}", directory, e.toString());
        }
        return aliases;
    }

    private void readAliases(Path configuration, List<Alias> aliases) {
        JsonNode options;
        try {
            options = jsonMapper.readTree(readFileContent(configuration)).path("compilerOptions");
        } catch (IOException e) {
            log.warn("Could not read path aliases from {}: {}", configuration, e.toString());
            return;
        }
        Path base = configuration.resolveSibling(options.path("baseUrl").asText("")).normalize();
        options.path("paths").properties().forEach(entry -> entry.getValue().forEach(target -> {
            String[] pattern = entry.getKey().split("\\*", 2);
            aliases.add(new Alias(pattern[0], pattern.length > 1 ? pattern[1] : "",
                base.resolve(target.asText().replaceFirst("\\*.*$", ""))));
        }));
        if (options.has("baseUrl")) {
            aliases.add(new Alias("", "", base));
        }
    }
}
