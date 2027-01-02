package com.docarchitect.core.scanner.impl.ruby;

import com.docarchitect.core.scanner.DeploymentFacts.Kind;
import com.docarchitect.core.scanner.base.AbstractServiceScanner;
import com.docarchitect.core.util.Technologies;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/**
 * Finds Ruby on Rails and other Rack applications.
 */
public class RubyServiceScanner extends AbstractServiceScanner {

    private static final List<Marker> MARKERS = List.of(
        marker("Rails", Kind.SERVICE, "Ruby on Rails"),
        marker("^\\s*run\\s", Kind.SERVICE, "Ruby"));

    @Override
    protected List<Marker> markers(Path file) {
        return MARKERS;
    }

    @Override
    protected List<String> pagePatterns() {
        return List.of("**/*.html.erb");
    }

    @Override
    public String getId() {
        return "ruby-services";
    }

    @Override
    public String getDisplayName() {
        return "Ruby Service Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.RUBY);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of("**/config.ru");
    }
}
