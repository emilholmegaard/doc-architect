package com.docarchitect.core.scanner.impl.javascript;

import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.base.AbstractSourceScanner;
import com.docarchitect.core.scanner.base.SourceText;
import com.docarchitect.core.util.Technologies;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds the MongoDB collections that JavaScript and TypeScript use with the official driver, such as
 * {@code db.collection('orders')}.
 *
 * <p>The code doesn't say which fields a document has, so the collections have none.</p>
 */
public class MongoCollectionScanner extends AbstractSourceScanner {

    private static final Pattern DRIVER = Pattern.compile("(?:require\\s*\\(\\s*|\\bfrom\\s+|\\bimport\\s+)[\"']mongodb[\"']");
    private static final Pattern COLLECTION = Pattern.compile("\\.(?:collection|createCollection)\\s*(?:<[^()]*>)?\\s*\\(\\s*[\"'`]([\\w.-]+)[\"'`]");
    private static final Pattern TEST = Pattern.compile("(?:^|.*/)(?:tests?|e2e|__tests__|specs?|api-spec)/.*|.*\\.(?:test|spec)\\.\\w+");

    private final Set<String> found = new HashSet<>();

    @Override
    public String getId() {
        return "mongodb-collections";
    }

    @Override
    public String getDisplayName() {
        return "MongoDB Collection Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.JAVASCRIPT, Technologies.TYPESCRIPT);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of("**/*.js", "**/*.mjs", "**/*.cjs", "**/*.ts");
    }

    @Override
    protected String technology() {
        return "MongoDB";
    }

    @Override
    public ScanResult scan(ScanContext context) {
        found.clear();
        return super.scan(context);
    }

    @Override
    protected boolean isRelevant(String content) {
        return DRIVER.matcher(content).find();
    }

    @Override
    protected void read(String path, String content, Findings findings) {
        if (TEST.matcher(path).matches()) {
            return;
        }
        Matcher collection = COLLECTION.matcher(SourceText.withoutComments(content));
        while (collection.find()) {
            String name = collection.group(1);
            if (found.add(name)) {
                findings.table(name, name, "collection", List.of(), null, "MongoDB collection in " + path);
            }
        }
    }
}
