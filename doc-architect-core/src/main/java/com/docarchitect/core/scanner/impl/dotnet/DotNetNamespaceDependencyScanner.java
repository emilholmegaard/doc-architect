package com.docarchitect.core.scanner.impl.dotnet;

import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.base.AbstractPackageDependencyScanner;
import com.docarchitect.core.util.Technologies;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds dependencies between C# namespaces, from {@code using} directives and from types that are used with their full
 * name.
 *
 * <p>{@code global using} directives apply to a whole project, so they are left out. They say nothing about a single
 * namespace.</p>
 */
public class DotNetNamespaceDependencyScanner extends AbstractPackageDependencyScanner {

    private static final Pattern COMMENTS_AND_STRINGS =
        Pattern.compile("/\\*.*?\\*/|//[^\\r\\n]*|@\"(?:[^\"]|\"\")*\"|\"(?:\\\\.|[^\"\\\\\\r\\n])*\"", Pattern.DOTALL);
    private static final Pattern NAMESPACE = Pattern.compile("^\\s*namespace\\s+([\\w.]+)", Pattern.MULTILINE);
    private static final Pattern TYPE = Pattern.compile(
        "\\b(?:class|interface|struct|enum|record(?:\\s+(?:class|struct))?)\\s+([A-Z]\\w*)");
    private static final Pattern GLOBAL_USING = Pattern.compile("^\\s*global\\s+using\\s[^;]*;", Pattern.MULTILINE);
    private static final Pattern USING = Pattern.compile(
        "^\\s*using\\s+(?:static\\s+)?(?:\\w+\\s*=\\s*)?(?:global::)?([\\w.]+)", Pattern.MULTILINE);
    private static final Pattern QUALIFIED_NAME = Pattern.compile("(?<![\\w.])[A-Z]\\w*(?:\\.[A-Z]\\w*)+");

    @Override
    public String getId() {
        return "dotnet-namespace-dependencies";
    }

    @Override
    public String getDisplayName() {
        return ".NET Namespace Dependency Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.CSHARP, Technologies.DOTNET);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of("**/*.cs");
    }

    @Override
    protected String technology() {
        return "C#";
    }

    @Override
    protected Optional<SourceFile> read(ScanContext context, Path file, String content) {
        String code = GLOBAL_USING.matcher(COMMENTS_AND_STRINGS.matcher(content).replaceAll(" ")).replaceAll("");
        Matcher namespaces = NAMESPACE.matcher(code);
        if (!namespaces.find()) {
            return Optional.empty();
        }
        Set<String> imports = new TreeSet<>();
        USING.matcher(code).results().forEach(match -> imports.add(match.group(1)));
        QUALIFIED_NAME.matcher(code).results().forEach(match -> imports.add(match.group()));
        String namespace = namespaces.group(1);
        Set<String> types = new TreeSet<>();
        TYPE.matcher(code).results().forEach(match -> types.add(namespace + "." + match.group(1)));
        return Optional.of(
            new SourceFile(file, project(context, file), namespace, types, imports));
    }

    @Override
    protected ImportResolver createResolver(ScanContext context, List<SourceFile> files) {
        return byDeclaredName(files);
    }

    private static String project(ScanContext context, Path file) {
        for (Path directory : directoriesAbove(context, file)) {
            try (DirectoryStream<Path> projects = Files.newDirectoryStream(directory, "*.csproj")) {
                for (Path project : projects) {
                    return project.getFileName().toString().replaceFirst("\\.csproj$", "");
                }
            } catch (IOException e) {
                return "";
            }
        }
        return "";
    }
}
