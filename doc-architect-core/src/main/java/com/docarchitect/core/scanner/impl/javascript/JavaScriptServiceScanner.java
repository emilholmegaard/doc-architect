package com.docarchitect.core.scanner.impl.javascript;

import com.docarchitect.core.scanner.DeploymentFacts.Evidence;
import com.docarchitect.core.scanner.DeploymentFacts.Kind;
import com.docarchitect.core.scanner.base.AbstractServiceScanner;
import com.docarchitect.core.util.Technologies;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Finds web apps and Node.js services by the dependencies and scripts in {@code package.json}.
 */
public class JavaScriptServiceScanner extends AbstractServiceScanner {

    /** More specific frameworks first, because Next.js apps also depend on React. */
    private static final List<Map.Entry<String, String>> APPS = List.of(Map.entry("next", "Next.js"),
        Map.entry("nuxt", "Nuxt"), Map.entry("react-native", "React Native"), Map.entry("@angular/core", "Angular"),
        Map.entry("vue", "Vue"), Map.entry("svelte", "Svelte"), Map.entry("react-dom", "React"));
    private static final List<Map.Entry<String, String>> SERVERS = List.of(Map.entry("@nestjs/core", "NestJS"),
        Map.entry("express", "Express"), Map.entry("fastify", "Fastify"), Map.entry("koa", "Koa"),
        Map.entry("@hapi/hapi", "hapi"), Map.entry("@apollo/server", "Apollo Server"));
    private static final List<String> COMPLETE_FRAMEWORKS = List.of("next", "nuxt", "react-native", "@angular/core");
    private static final List<String> BUNDLERS = List.of("vite", "webpack", "react-scripts", "@vue/cli-service", "parcel",
        "@rspack/core", "@rsbuild/core", "esbuild", "rollup", "@sveltejs/kit", "gatsby", "@remix-run/react");
    private static final List<String> LIBRARY_FIELDS = List.of("exports", "module", "types", "typings", "peerDependencies");

    private final ObjectMapper json = new ObjectMapper();

    @Override
    public String getId() {
        return "javascript-services";
    }

    @Override
    public String getDisplayName() {
        return "JavaScript Service Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.JAVASCRIPT, Technologies.TYPESCRIPT);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of("**/package.json");
    }

    @Override
    protected List<Marker> markers(Path file) {
        return List.of();
    }

    @Override
    protected List<Evidence> inspect(String path, Path file, String content) throws IOException {
        JsonNode project = json.readTree(content);
        // Some images start the program without a script
        boolean starts = Stream.of("start", "dev", "serve").anyMatch(project.path("scripts")::has)
            || Files.exists(file.resolveSibling("Dockerfile"));
        if (!starts || LIBRARY_FIELDS.stream().anyMatch(project::has)) {
            return List.of();
        }
        JsonNode dependencies = project.path("dependencies");
        // Component libraries and e-mail templates use React too, but don't bundle an app
        boolean isApp = COMPLETE_FRAMEWORKS.stream().anyMatch(dependencies::has) || BUNDLERS.stream()
            .anyMatch(bundler -> dependencies.has(bundler) || project.path("devDependencies").has(bundler));
        return (isApp ? find(APPS, dependencies) : Optional.<String>empty())
            .map(app -> List.of(new Evidence(path, Kind.SERVICE, app), new Evidence(path, Kind.USER_INTERFACE, null)))
            .or(() -> find(SERVERS, dependencies).map(server -> List.of(new Evidence(path, Kind.SERVICE, server))))
            .orElse(List.of());
    }

    private static Optional<String> find(List<Map.Entry<String, String>> frameworks, JsonNode dependencies) {
        return frameworks.stream().filter(framework -> dependencies.has(framework.getKey())).map(Map.Entry::getValue).findFirst();
    }
}
