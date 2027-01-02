package com.docarchitect.core.scanner.impl.elixir;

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
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds Elixir applications and their dependencies in {@code mix.exs} files.
 */
public class MixDependencyScanner extends AbstractScanner {

    private static final int PRIORITY = 10;
    private static final Pattern APP = Pattern.compile("\\bapp:\\s*:(\\w+)");
    private static final Pattern DEPENDENCY = Pattern.compile("^\\s*\\{:(\\w+)\\s*,\\s*(?:\"([^\"]+)\")?(.*)$", Pattern.MULTILINE);

    @Override
    public String getId() {
        return "mix-dependencies";
    }

    @Override
    public String getDisplayName() {
        return "Mix Dependency Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.ELIXIR);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of("**/mix.exs");
    }

    @Override
    public int getPriority() {
        return PRIORITY;
    }

    @Override
    public boolean appliesTo(ScanContext context) {
        return hasAnyFiles(context, "**/mix.exs");
    }

    @Override
    public ScanResult scan(ScanContext context) {
        List<Component> components = new ArrayList<>();
        List<Dependency> dependencies = new ArrayList<>();
        for (Path file : context.findFiles("**/mix.exs").sorted().toList()) {
            try {
                String content = readFileContent(file);
                Matcher app = APP.matcher(content);
                if (!app.find()) {
                    continue;
                }
                String id = IdGenerator.generate(Technologies.ELIXIR, app.group(1));
                components.add(new Component(id, app.group(1), ComponentType.SERVICE, "Elixir application", Technologies.ELIXIR,
                    file.toAbsolutePath().getParent().toString(), Map.of()));
                DEPENDENCY.matcher(content).results().forEach(dependency -> {
                    String options = dependency.group(3);
                    boolean isForDevelopment = options.matches(".*\\bonly:.*") && !options.contains(":prod");
                    dependencies.add(new Dependency(id, "hex.pm", dependency.group(1), dependency.group(2),
                        isForDevelopment ? "test" : "compile", true));
                });
            } catch (IOException e) {
                log.warn("Failed to read {}: {}", file, e.getMessage());
            }
        }
        log.info("Found {} Elixir applications with {} dependencies", components.size(), dependencies.size());
        return buildSuccessResult(components, dependencies, List.of(), List.of(), List.of(), List.of(), List.of());
    }
}
