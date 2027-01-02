package com.docarchitect.core.scanner.impl.python;

import com.docarchitect.core.model.ApiEndpoint;
import com.docarchitect.core.model.ApiType;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.base.AbstractScanner;
import com.docarchitect.core.util.Technologies;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds the endpoints of Django and Django REST Framework applications.
 *
 * <p>It starts at the module that {@code ROOT_URLCONF} names and follows each {@code include}:</p>
 * <pre>{@code
 * urlpatterns = [
 *     path("api/", include("shop.orders.urls")),
 *     path("health/", health),
 * ]
 * }</pre>
 *
 * <p>The HTTP methods come from {@code as_view({"get": "list"})}, from the methods of the view class and its base classes,
 * from decorators such as {@code @api_view(["POST"])}, or from the classes that code registers in a router. A view that
 * doesn't say which methods it accepts counts as GET.</p>
 *
 * @see DjangoRoutes
 */
public class DjangoRouteScanner extends AbstractScanner {

    private static final String PYTHON_FILES = "**/*.py";
    private static final Pattern ROUTES = Pattern.compile("^urlpatterns\\s*(?::[^=\\n]+)?\\+?=", Pattern.MULTILINE);
    private static final Pattern ROOT = Pattern.compile("^\\s*ROOT_URLCONF\\s*=\\s*['\"]([\\w.]+)['\"]", Pattern.MULTILINE);

    @Override
    public String getId() {
        return "django-rest";
    }

    @Override
    public String getDisplayName() {
        return "Django Route Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.PYTHON);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of(PYTHON_FILES);
    }

    @Override
    public int getPriority() {
        return 50;
    }

    @Override
    public boolean appliesTo(ScanContext context) {
        return hasAnyFiles(context, "**/urls.py", "**/urls/**/*.py", "**/settings.py", "**/settings/*.py");
    }

    @Override
    public ScanResult scan(ScanContext context) {
        List<Path> files = context.findFiles(PYTHON_FILES).sorted().toList();
        List<String> candidates = new ArrayList<>();
        List<String> named = new ArrayList<>();
        for (Path file : files) {
            try {
                String content = readFileContent(file);
                if (ROUTES.matcher(content).find()) {
                    candidates.add(PythonModules.moduleName(context.rootPath(), file));
                }
                Matcher root = ROOT.matcher(content);
                while (root.find()) {
                    named.add(root.group(1));
                }
            } catch (IOException e) {
                log.debug("Failed to read {}: {}", file, e.getMessage());
            }
        }
        PythonModules modules = PythonModules.of(context.rootPath(), files);
        Set<String> roots = new HashSet<>();
        named.forEach(name -> roots.add(modules.known(name, "")));

        List<ApiEndpoint> endpoints = new DjangoRoutes(modules).read(candidates, roots).stream().map(route ->
            new ApiEndpoint(route.handler().substring(0, Math.max(0, route.handler().lastIndexOf('.'))), ApiType.REST,
                "/" + route.path().replaceFirst("^/", ""), route.method(), route.handler(), null, null, null)).toList();
        log.info("Found {} Django endpoints", endpoints.size());
        return buildSuccessResult(List.of(), List.of(), endpoints, List.of(), List.of(), List.of(), List.of());
    }
}
