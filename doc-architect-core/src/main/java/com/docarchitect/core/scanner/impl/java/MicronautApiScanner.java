package com.docarchitect.core.scanner.impl.java;

import com.docarchitect.core.scanner.base.AbstractJvmApiScanner;
import com.docarchitect.core.scanner.base.JvmAnnotations;
import com.docarchitect.core.util.Technologies;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Scanner for REST endpoints of Micronaut controllers in Java and Kotlin.
 *
 * <p>Reads {@code @Controller("/policies")} on classes and {@code @Get}, {@code @Post}, {@code @Put}, {@code @Delete},
 * {@code @Patch}, {@code @Head} and {@code @Options} on their methods and on the methods of their interfaces.
 */
public class MicronautApiScanner extends AbstractJvmApiScanner {

    private static final Set<String> METHODS = Set.of("Get", "Post", "Put", "Delete", "Patch", "Head", "Options");

    @Override
    public String getId() {
        return "micronaut-api";
    }

    @Override
    public String getDisplayName() {
        return "Micronaut API Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.JAVA, Technologies.KOTLIN);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of("**/*.java", "**/*.kt");
    }

    @Override
    protected boolean usesFramework(String content) {
        return content.contains("io.micronaut.http.annotation");
    }

    @Override
    protected List<String> controllerPaths(JvmAnnotations.Type type) {
        return type.annotation("Controller").map(controller -> {
            List<String> paths = controller.texts("value");
            return paths.isEmpty() ? List.of("") : paths;
        }).orElse(List.of());
    }

    @Override
    protected Optional<Route> route(JvmAnnotations.Annotation annotation) {
        return METHODS.contains(annotation.name())
            ? Optional.of(new Route(List.of(annotation.name().toUpperCase(Locale.ROOT)),
                annotation.texts("value", "uri", "uris")))
            : Optional.empty();
    }
}
