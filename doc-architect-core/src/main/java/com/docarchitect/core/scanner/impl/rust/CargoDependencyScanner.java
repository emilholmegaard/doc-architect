package com.docarchitect.core.scanner.impl.rust;

import com.docarchitect.core.model.Component;
import com.docarchitect.core.model.ComponentType;
import com.docarchitect.core.model.Dependency;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.base.AbstractScanner;
import com.docarchitect.core.util.IdGenerator;
import com.docarchitect.core.util.Technologies;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds Rust packages and their dependencies in {@code Cargo.toml} files. Versions can be in the workspace.
 */
public class CargoDependencyScanner extends AbstractScanner {

    private static final int PRIORITY = 10;
    private static final Pattern SECTION = Pattern.compile("^\\s*\\[+([^\\]]+)]+\\s*(?:#.*)?$");
    private static final Pattern ENTRY = Pattern.compile("^\\s*\"?([\\w-]+)\"?(?:\\.(\\w+))?\\s*=\\s*(.*)$");
    private static final Pattern DEPENDENCIES = Pattern.compile("(?:.*\\.)?(dev-|build-)?dependencies(?:\\.\"?([\\w-]+)\"?)?");
    private static final Pattern VERSION = Pattern.compile("^\"([^\"]+)\"|\\bversion\\s*=\\s*\"([^\"]+)\"");
    private static final Pattern PACKAGE = Pattern.compile("\\bpackage\\s*=\\s*\"([^\"]+)\"");
    private static final Pattern DATABASE_FEATURE = Pattern.compile("\"(postgres|mysql|sqlite)\\w*\"");
    private static final String WORKSPACE = "workspace.dependencies";

    private record Crate(String name, String version, String scope, String value) {
    }

    @Override
    public String getId() {
        return "cargo-dependencies";
    }

    @Override
    public String getDisplayName() {
        return "Cargo Dependency Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.RUST);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of("**/Cargo.toml");
    }

    @Override
    public int getPriority() {
        return PRIORITY;
    }

    @Override
    public boolean appliesTo(ScanContext context) {
        return hasAnyFiles(context, "**/Cargo.toml");
    }

    @Override
    public ScanResult scan(ScanContext context) {
        Map<Path, String> files = new HashMap<>();
        Map<String, Crate> workspace = new HashMap<>();
        context.findFiles("**/Cargo.toml").sorted().forEach(file -> {
            try {
                String content = readFileContent(file);
                files.put(file, content);
                crates(content, true).forEach(crate -> workspace.putIfAbsent(crate.name(), crate));
            } catch (IOException e) {
                log.warn("Failed to read {}: {}", file, e.getMessage());
            }
        });
        List<Component> components = new ArrayList<>();
        List<Dependency> dependencies = new ArrayList<>();
        files.keySet().stream().sorted().forEach(file -> {
            String content = files.get(file);
            String name = packageName(content);
            if (name == null) {
                return;
            }
            String id = IdGenerator.generate(Technologies.RUST, name);
            components.add(new Component(id, name, ComponentType.SERVICE, "Rust package", Technologies.RUST,
                file.toAbsolutePath().getParent().toString(), Map.of()));
            for (Crate crate : crates(content, false)) {
                Crate shared = workspace.get(crate.name());
                String version = crate.version() != null || shared == null ? crate.version() : shared.version();
                String value = crate.value() + (shared == null ? "" : shared.value());
                Matcher renamed = PACKAGE.matcher(value);
                String artifact = renamed.find() ? renamed.group(1) : crate.name();
                dependencies.add(new Dependency(id, "crates.io", artifact, version, crate.scope(), true));
                // Libraries such as Diesel and SQLx support several databases
                DATABASE_FEATURE.matcher(value).results().map(feature -> feature.group(1)).distinct().forEach(database ->
                    dependencies.add(new Dependency(id, "crates.io/" + artifact, database, version, crate.scope(), true)));
            }
        });
        log.info("Found {} Rust packages with {} dependencies", components.size(), dependencies.size());
        return buildSuccessResult(components, dependencies.stream().distinct().toList(), List.of(), List.of(), List.of(),
            List.of(), List.of());
    }

    private static String packageName(String content) {
        String section = "";
        for (String line : content.split("\n")) {
            Matcher header = SECTION.matcher(line);
            Matcher entry = ENTRY.matcher(line);
            if (header.matches()) {
                section = header.group(1).trim();
            } else if (section.equals("package") && entry.matches() && entry.group(1).equals("name")) {
                return entry.group(3).replaceAll("^\"|\".*$", "");
            }
        }
        return null;
    }

    private static List<Crate> crates(String content, boolean isWorkspace) {
        List<Crate> crates = new ArrayList<>();
        // An entry such as "features = [" can go on for several lines
        String[] lines = content.replaceAll("(?m)\\s+#.*$|^#.*$", "").replaceAll(",\\s*\n\\s*", ", ")
            .replaceAll("\\[\\s*\n\\s*", "[").split("\n");
        String scope = null;
        String single = null;
        StringBuilder value = new StringBuilder();
        for (int i = 0; i <= lines.length; i++) {
            Matcher header = i < lines.length ? SECTION.matcher(lines[i]) : null;
            if (header == null || header.matches()) {
                if (single != null) {
                    crates.add(crate(single, value.toString(), scope));
                }
                Matcher section = DEPENDENCIES.matcher(header == null ? "" : header.group(1).trim());
                boolean isDependencies = section.matches() && header.group(1).trim().startsWith(WORKSPACE) == isWorkspace;
                scope = !isDependencies ? null : section.group(1) == null ? "compile" : section.group(1).startsWith("dev") ? "test" : "build";
                single = isDependencies ? section.group(2) : null;
                value.setLength(0);
            } else if (single != null) {
                value.append(lines[i]).append('\n');
            } else if (scope != null) {
                Matcher entry = ENTRY.matcher(lines[i]);
                if (entry.matches()) {
                    crates.add(crate(entry.group(1), entry.group(3), scope));
                }
            }
        }
        return crates;
    }

    private static Crate crate(String name, String value, String scope) {
        Matcher version = VERSION.matcher(value);
        return new Crate(name, !version.find() ? null : version.group(1) != null ? version.group(1) : version.group(2), scope, value);
    }
}
