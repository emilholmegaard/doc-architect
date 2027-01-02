package com.docarchitect.core.scanner.impl.rust;

import com.docarchitect.core.scanner.base.AbstractSourceScanner;
import com.docarchitect.core.scanner.base.RouteGroups;
import com.docarchitect.core.scanner.base.SourceText;
import com.docarchitect.core.util.Technologies;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds the endpoints of Actix Web, Axum and Rocket, with the paths of the scopes around them.
 */
public class RustApiScanner extends AbstractSourceScanner {

    private static final Pattern CALL = Pattern.compile("\\b(scope|resource|nest|route)\\s*\\(");
    private static final Pattern METHOD = Pattern.compile("\\b(get|post|put|delete|patch|head|options|any)\\s*(?:::<[^>]*>)?\\(");
    private static final Pattern HANDLER = Pattern.compile("\\bto\\s*\\(\\s*([\\w:]+)|\\b(?:get|post|put|delete|patch|head|options|any)\\s*\\(\\s*([\\w:]+)");
    /** Actix and Rocket can have the route above the function. */
    private static final Pattern ATTRIBUTE = Pattern.compile(
        "#\\[\\s*(?:\\w+::)*(get|post|put|delete|patch|head|options)\\s*\\(\\s*\"([^\"]*)\"[^\\]]*][^{;]*?\\bfn\\s+(\\w+)");
    private static final Pattern FRAMEWORK = Pattern.compile("\\b(actix_web|axum|rocket|poem|salvo|utoipa_axum|utoipa_actix_web)\\b");

    private record Scope(String path, int from, int to) {
    }

    @Override
    public String getId() {
        return "rust-api";
    }

    @Override
    public String getDisplayName() {
        return "Rust API Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.RUST);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of("**/*.rs");
    }

    @Override
    protected String technology() {
        return "Rust";
    }

    @Override
    protected boolean isRelevant(String content) {
        return FRAMEWORK.matcher(content).find();
    }

    @Override
    protected void read(String path, String content, Findings findings) {
        String text = RustText.clean(content);
        String component = path.replaceAll("\\.rs$", "");
        List<Scope> scopes = new ArrayList<>();
        Matcher call = CALL.matcher(text);
        while (call.find()) {
            int open = call.end() - 1;
            List<String> arguments = SourceText.arguments(text, open);
            Optional<String> first = arguments.stream().findFirst().flatMap(SourceText::literal);
            String prefix = scopes.stream().filter(scope -> scope.from() <= call.start() && call.start() < scope.to())
                .map(Scope::path).reduce("", RouteGroups::join);
            if (!call.group(1).equals("route")) {
                // Axum has the nested routes in the call itself, Actix adds them to the scope with calls after it
                int close = SourceText.closing(text, open);
                int end = call.group(1).equals("nest") ? close : expressionEnd(text, close + 1);
                first.ifPresent(literal -> scopes.add(new Scope(literal, open, end)));
            } else if (!arguments.isEmpty() && (first.isPresent() && arguments.size() > 1 || arguments.size() == 1)) {
                String handlers = arguments.getLast();
                Matcher handler = HANDLER.matcher(handlers);
                String name = handler.find() ? handler.group(1) != null ? handler.group(1) : handler.group(2) : null;
                METHOD.matcher(handlers).results().map(method -> method.group(1)).distinct().forEach(method ->
                    findings.endpoint(component, method.equals("any") ? RouteGroups.ANY : method.toUpperCase(Locale.ROOT),
                        RouteGroups.join(prefix, first.filter(literal -> arguments.size() > 1).orElse("")), name));
            }
        }
        ATTRIBUTE.matcher(text).results().forEach(route -> findings.endpoint(component,
            route.group(1).toUpperCase(Locale.ROOT), route.group(2), route.group(3)));
    }

    /** Returns the end of a chain of calls: the next comma, semicolon or closing bracket outside its own brackets. */
    private static int expressionEnd(String text, int start) {
        int position = start;
        while (position > 0 && position < text.length()) {
            char c = text.charAt(position);
            if (c == '(' || c == '{' || c == '[') {
                int close = SourceText.closing(text, position);
                if (close < 0) {
                    return text.length();
                }
                position = close;
            } else if (c == ',' || c == ';' || c == ')' || c == '}' || c == ']') {
                return position;
            }
            position++;
        }
        return text.length();
    }
}
