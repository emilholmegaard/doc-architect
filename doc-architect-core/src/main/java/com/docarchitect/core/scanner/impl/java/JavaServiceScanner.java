package com.docarchitect.core.scanner.impl.java;

import com.docarchitect.core.scanner.DeploymentFacts.Kind;
import com.docarchitect.core.scanner.base.AbstractServiceScanner;
import com.docarchitect.core.util.Technologies;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/**
 * Finds services written in Java or Kotlin, such as Spring Boot, Micronaut and Quarkus applications.
 */
public class JavaServiceScanner extends AbstractServiceScanner {

    private static final List<Marker> FRAMEWORKS = List.of(
        marker("@SpringBootApplication|SpringApplication\\s*\\.\\s*run|SpringApplicationBuilder|@EnableAutoConfiguration"
            + "|extends\\s+SpringBootServletInitializer", Kind.SERVICE, "Spring Boot"),
        marker("\\bMicronaut\\s*\\.\\s*(run|build)", Kind.SERVICE, "Micronaut"),
        marker("@QuarkusMain|Quarkus\\s*\\.\\s*run", Kind.SERVICE, "Quarkus"),
        marker("\\bJavalin\\s*\\.\\s*create", Kind.SERVICE, "Javalin"),
        marker("static\\s+void\\s+main\\s*\\(", Kind.PROGRAM, "Java"),
        marker("^\\s*(suspend\\s+)?fun\\s+main\\s*\\(", Kind.PROGRAM, "Kotlin"));

    @Override
    protected List<Marker> markers(Path file) {
        return FRAMEWORKS;
    }

    @Override
    protected List<String> pagePatterns() {
        return List.of("**/resources/templates/**/*.html", "**/resources/static/**/index.html", "**/webapp/**/*.jsp");
    }

    @Override
    public String getId() {
        return "java-services";
    }

    @Override
    public String getDisplayName() {
        return "Java Service Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.JAVA, Technologies.KOTLIN);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of("**/*.java", "**/*.kt");
    }
}
