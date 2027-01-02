package com.docarchitect.core.scanner.impl.elixir;

import com.docarchitect.core.scanner.base.AbstractServiceScanner;
import com.docarchitect.core.scanner.DeploymentFacts.Evidence;
import com.docarchitect.core.scanner.DeploymentFacts.Kind;
import com.docarchitect.core.util.Technologies;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/**
 * Finds Elixir applications in {@code mix.exs} files. A library has no module that starts it.
 */
public class ElixirServiceScanner extends AbstractServiceScanner {

    @Override
    protected List<Marker> markers(Path file) {
        return List.of();
    }

    @Override
    protected List<Evidence> inspect(String path, Path file, String content) {
        if (!content.matches("(?s).*\\bmod:\\s*\\{.*")) {
            return List.of();
        }
        return content.contains("{:phoenix,") ? List.of(new Evidence(path, Kind.SERVICE, "Phoenix"))
            : List.of(new Evidence(path, Kind.PROGRAM, "Elixir"));
    }

    @Override
    protected List<String> pagePatterns() {
        return List.of("**/*.html.heex", "**/*.html.eex");
    }

    @Override
    public String getId() {
        return "elixir-services";
    }

    @Override
    public String getDisplayName() {
        return "Elixir Service Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.ELIXIR);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of("**/mix.exs");
    }
}
