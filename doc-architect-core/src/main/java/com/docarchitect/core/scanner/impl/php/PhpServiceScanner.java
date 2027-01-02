package com.docarchitect.core.scanner.impl.php;

import com.docarchitect.core.scanner.DeploymentFacts.Kind;
import com.docarchitect.core.scanner.base.AbstractServiceScanner;
import com.docarchitect.core.util.Technologies;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/**
 * Finds Laravel and Symfony applications.
 */
public class PhpServiceScanner extends AbstractServiceScanner {

    private static final List<Marker> LARAVEL = List.of(marker("artisan|Illuminate|LARAVEL_START", Kind.SERVICE, "Laravel"));
    private static final List<Marker> SYMFONY = List.of(marker("Symfony|Kernel", Kind.SERVICE, "Symfony"));

    @Override
    protected List<Marker> markers(Path file) {
        return file.endsWith("artisan") ? LARAVEL : SYMFONY;
    }

    @Override
    protected List<String> pagePatterns() {
        return List.of("**/*.blade.php", "**/*.html.twig");
    }

    @Override
    public String getId() {
        return "php-services";
    }

    @Override
    public String getDisplayName() {
        return "PHP Service Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.PHP);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of("**/artisan", "**/bin/console");
    }
}
