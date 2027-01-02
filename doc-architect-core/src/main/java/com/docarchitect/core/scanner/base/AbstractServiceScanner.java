package com.docarchitect.core.scanner.base;

import com.docarchitect.core.scanner.DeploymentFacts;
import com.docarchitect.core.scanner.DeploymentFacts.Evidence;
import com.docarchitect.core.scanner.DeploymentFacts.Kind;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Base class for scanners that find the services and apps of one technology.
 *
 * <p>A subclass only knows how its frameworks start a service and where their pages are. Which files belong to the same
 * service, and how services use each other, doesn't depend on the technology and is worked out later.</p>
 */
public abstract class AbstractServiceScanner extends AbstractScanner {

    /**
     * Something in a file that shows how the code runs.
     *
     * @param pattern found anywhere in the file
     * @param kind what it shows
     * @param technology framework or language, or null
     */
    protected record Marker(Pattern pattern, Kind kind, String technology) {}

    /**
     * Creates a marker.
     *
     * @param pattern regular expression, where ^ and $ match at line breaks
     * @param kind what the text shows
     * @param technology framework or language, or null
     * @return the marker
     */
    protected static Marker marker(String pattern, Kind kind, String technology) {
        return new Marker(Pattern.compile(pattern, Pattern.MULTILINE), kind, technology);
    }

    /**
     * Returns what to look for in a file.
     *
     * @param file a source file with one of the supported patterns
     * @return markers for this kind of file
     */
    protected abstract List<Marker> markers(Path file);

    /**
     * Returns the patterns of files that are pages.
     *
     * @return glob patterns, empty if the technology has no pages
     */
    protected List<String> pagePatterns() {
        return List.of();
    }

    /**
     * Reads what a file says about how the code runs.
     *
     * @param path path relative to the project
     * @param file the file
     * @param content text of the file
     * @return the evidence
     * @throws IOException if the file is broken
     */
    protected List<Evidence> inspect(String path, Path file, String content) throws IOException {
        return markers(file).stream().filter(marker -> marker.pattern().matcher(content).find())
            .map(marker -> new Evidence(path, marker.kind(), marker.technology())).toList();
    }

    @Override
    public int getPriority() {
        return 80;
    }

    @Override
    public boolean appliesTo(ScanContext context) {
        return hasAnyFiles(context, getSupportedFilePatterns().toArray(String[]::new));
    }

    @Override
    public ScanResult scan(ScanContext context) {
        List<Evidence> evidence = new ArrayList<>();
        files(context, getSupportedFilePatterns().stream()).forEach(file -> {
            String path = AbstractPackageDependencyScanner.relativePath(context, file);
            try {
                evidence.addAll(inspect(path, file, readFileContent(file)));
            } catch (IOException e) {
                log.debug("Failed to read {}: {}", path, e.getMessage());
            }
        });
        files(context, pagePatterns().stream()).forEach(file -> evidence.add(new Evidence(
            AbstractPackageDependencyScanner.relativePath(context, file), Kind.USER_INTERFACE, null)));
        return ScanResult.of(getId(), new DeploymentFacts(null, null, evidence), List.of());
    }

    private static Stream<Path> files(ScanContext context, Stream<String> patterns) {
        return patterns.flatMap(context::findFiles).distinct().sorted();
    }
}
