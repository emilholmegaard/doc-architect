package com.docarchitect.core.scanner.impl.dotnet;

import com.docarchitect.core.scanner.DeploymentFacts.Evidence;
import com.docarchitect.core.scanner.DeploymentFacts.Kind;
import com.docarchitect.core.scanner.base.AbstractServiceScanner;
import com.docarchitect.core.util.Technologies;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Finds .NET services and apps by the SDK and settings of their projects.
 */
public class DotNetServiceScanner extends AbstractServiceScanner {

    private static final List<Marker> PROJECT_KINDS = List.of(
        marker("Aspire\\.AppHost\\.Sdk|<IsAspireHost>\\s*true|Aspire\\.Hosting\\.AppHost", Kind.ORCHESTRATOR, null),
        marker("Microsoft\\.NET\\.Sdk\\.Web\\b", Kind.SERVICE, "ASP.NET Core"),
        marker("Microsoft\\.NET\\.Sdk\\.Worker\\b", Kind.SERVICE, ".NET"),
        marker("Microsoft\\.NET\\.Sdk\\.BlazorWebAssembly", Kind.SERVICE, "Blazor"),
        marker("Microsoft\\.NET\\.Sdk\\.BlazorWebAssembly", Kind.USER_INTERFACE, null),
        marker("(?i)<UseMaui>\\s*true", Kind.SERVICE, ".NET MAUI"),
        marker("(?i)<UseMaui>\\s*true", Kind.USER_INTERFACE, null),
        marker("(?i)<OutputType>\\s*(Win)?Exe", Kind.PROGRAM, ".NET"));

    private static final Pattern TEST_PROJECT = Pattern.compile("Microsoft\\.NET\\.Test\\.Sdk|(?i)<IsTestProject>\\s*true");

    @Override
    protected List<Marker> markers(Path file) {
        return PROJECT_KINDS;
    }

    @Override
    protected List<Evidence> inspect(String path, Path file, String content) throws IOException {
        return TEST_PROJECT.matcher(content).find() ? List.of() : super.inspect(path, file, content);
    }

    @Override
    protected List<String> pagePatterns() {
        return List.of("**/*.razor", "**/*.cshtml", "**/*.aspx");
    }

    @Override
    public String getId() {
        return "dotnet-services";
    }

    @Override
    public String getDisplayName() {
        return ".NET Service Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.CSHARP);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of("**/*.csproj", "**/*.fsproj", "**/*.vbproj");
    }
}
