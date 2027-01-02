package com.docarchitect.core.scanner.impl.go;

import com.docarchitect.core.scanner.DeploymentFacts.Kind;
import com.docarchitect.core.scanner.base.AbstractServiceScanner;
import com.docarchitect.core.util.Technologies;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/**
 * Finds Go programs, and whether they start a server.
 */
public class GoServiceScanner extends AbstractServiceScanner {

    private static final List<Marker> MARKERS = List.of(
        marker("^package\\s+main\\b[\\s\\S]*^func\\s+main\\s*\\(", Kind.PROGRAM, "Go"),
        marker("http\\.ListenAndServe|http\\.Server\\{|grpc\\.NewServer\\(|\\bgin\\.(New|Default)\\(|echo\\.New\\(|fiber\\.New\\(",
            Kind.SERVER, null));

    @Override
    protected List<Marker> markers(Path file) {
        return MARKERS;
    }

    @Override
    public String getId() {
        return "go-services";
    }

    @Override
    public String getDisplayName() {
        return "Go Service Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.GO);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of("**/*.go");
    }
}
