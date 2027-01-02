package com.docarchitect.core.scanner.impl.javascript;

import com.docarchitect.core.scanner.base.AbstractSourceScanner;
import com.docarchitect.core.scanner.base.RouteGroups;
import com.docarchitect.core.scanner.base.SourceText;
import com.docarchitect.core.util.Technologies;

import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds the endpoints of Next.js applications, where the path of a file is the path of its endpoint.
 */
public class NextApiScanner extends AbstractSourceScanner {

    private static final Pattern ROUTE_FILE = Pattern.compile("(?:^|/)app/(?:(.*)/)?route\\.[jt]sx?$");
    private static final Pattern PAGE_FILE = Pattern.compile("(?:^|/)pages/(api/.*)\\.[jt]sx?$");
    private static final Pattern EXPORT = Pattern.compile(
        "export\\s+(?:async\\s+)?(?:function\\s+|const\\s+|let\\s+)(GET|POST|PUT|DELETE|PATCH|HEAD|OPTIONS)\\b");
    private static final Pattern EXPORT_LIST = Pattern.compile("export\\s*(?:const\\s*)?\\{([^}]*)}");
    private static final Pattern METHOD = Pattern.compile("\\b(GET|POST|PUT|DELETE|PATCH)\\b");
    private static final Pattern CHECKED_METHOD = Pattern.compile(
        "(?:method\\s*[!=]==?\\s*|case\\s+)[\"'](GET|POST|PUT|DELETE|PATCH)[\"']|^\\s*(GET|POST|PUT|DELETE|PATCH):", Pattern.MULTILINE);
    /** Folders that are not in the URL: groups such as "(shop)" and slots such as "@modal". */
    private static final Pattern HIDDEN_FOLDER = Pattern.compile("(^|/)(\\([^)/]*\\)|@[^/]+)(?=/|$)");

    @Override
    public String getId() {
        return "nextjs-api";
    }

    @Override
    public String getDisplayName() {
        return "Next.js API Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.JAVASCRIPT, Technologies.TYPESCRIPT);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of("**/route.ts", "**/route.js", "**/route.tsx", "**/pages/api/**/*.ts", "**/pages/api/**/*.js", "**/pages/api/**/*.tsx");
    }

    @Override
    protected String technology() {
        return "Next.js";
    }

    @Override
    protected boolean isRelevant(String content) {
        return content.contains("export");
    }

    @Override
    protected void read(String path, String content, Findings findings) {
        Set<String> methods = new TreeSet<>();
        String url;
        Matcher route = ROUTE_FILE.matcher(path);
        Matcher page = PAGE_FILE.matcher(path);
        String text = SourceText.withoutComments(content);
        if (route.find()) {
            url = HIDDEN_FOLDER.matcher(route.group(1) == null ? "" : route.group(1)).replaceAll("");
            EXPORT.matcher(text).results().forEach(export -> methods.add(export.group(1)));
            EXPORT_LIST.matcher(text).results().forEach(list ->
                METHOD.matcher(list.group(1)).results().forEach(method -> methods.add(method.group(1))));
        } else if (page.find() && text.contains("export default")) {
            url = page.group(1).replaceAll("(^|/)index$", "");
            CHECKED_METHOD.matcher(text).results()
                .forEach(method -> methods.add(method.group(1) != null ? method.group(1) : method.group(2)));
            if (methods.isEmpty()) {
                methods.add(RouteGroups.ANY);
            }
        } else {
            return;
        }
        String component = path.replaceAll("\\.\\w+$", "");
        methods.forEach(method -> findings.endpoint(component, method, url.replaceAll("^/+", ""), path));
    }
}
