package com.docarchitect.core.scanner.base;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Replaces the names of text constants by their values in Java and Kotlin source code, because annotations often use them:
 * {@code @GetMapping(Paths.USERS)} or {@code @GetMapping("/${Paths.USERS}/{id}")}.
 */
final class JvmConstants {

    private static final String NAME = "[A-Z][A-Z0-9_]*[A-Z0-9]";
    private static final Pattern CONSTANT = Pattern.compile(
        "(?:\\bconst\\s+val|\\bstatic\\s+final\\s+String|\\bfinal\\s+static\\s+String)\\s+(" + NAME + ")\\s*(?::\\s*String\\s*)?=\\s*"
            + "((?:\"[^\"\\n]*\"|[\\w.]+)(?:\\s*\\+\\s*(?:\"[^\"\\n]*\"|[\\w.]+))*)");
    private static final Pattern TYPE = Pattern.compile("(?<![\\w.:@])(?:class|interface|object|record|enum)\\s+(\\w+)");
    private static final Pattern TEMPLATE = Pattern.compile("\\$\\{((?:\\w+\\.)*" + NAME + ")}|\\$(" + NAME + ")\\b");
    private static final Pattern REFERENCE = Pattern.compile("\"[^\"\\n]*\"|(?<![\\w.])(?:\\w+\\.)*" + NAME + "(?![\\w(.])");
    private static final Pattern SUM = Pattern.compile("\"\\s*\\+\\s*\"");
    private static final Pattern ANNOTATION = Pattern.compile("@(?:\\w+:)?[\\w.]+\\s*(\\()");
    private static final int MAX_STEPS = 8;

    /** Values by name, and then by the type that has the constant. */
    private final Map<String, Map<String, String>> values = new HashMap<>();

    /**
     * Collects the constants of a project.
     *
     * @param sources source code of all files
     */
    JvmConstants(List<String> sources) {
        for (String source : sources) {
            Matcher constant = CONSTANT.matcher(source);
            while (constant.find()) {
                String type = typeBefore(source, constant.start());
                values.computeIfAbsent(constant.group(1), key -> new HashMap<>()).putIfAbsent(type, constant.group(2));
            }
        }
    }

    /**
     * Replaces the constants in the annotations of a file.
     *
     * @param source source code
     * @return the code with texts instead of the names
     */
    String inline(String source) {
        if (values.isEmpty()) {
            return source;
        }
        StringBuilder result = new StringBuilder();
        Matcher annotation = ANNOTATION.matcher(source);
        int position = 0;
        while (annotation.find(position)) {
            int close = SourceText.closing(source, annotation.start(1));
            if (close < 0) {
                break;
            }
            result.append(source, position, annotation.start(1)).append(evaluate(source.substring(annotation.start(1), close + 1),
                typeBefore(source, annotation.start()), 0));
            position = close + 1;
        }
        return result.append(source.substring(position)).toString();
    }

    /** Returns the last type that starts before a position. Constants in it can be used without its name. */
    private static String typeBefore(String source, int position) {
        return TYPE.matcher(source).region(0, position).results().reduce((first, last) -> last).map(match -> match.group(1)).orElse("");
    }

    private String evaluate(String code, String owner, int step) {
        if (step > MAX_STEPS) {
            return code;
        }
        String replaced = REFERENCE.matcher(code).replaceAll(match -> {
            String found = match.group();
            String value = found.startsWith("\"") ? TEMPLATE.matcher(found).replaceAll(name -> {
                String reference = name.group(1) == null ? name.group(2) : name.group(1);
                return Matcher.quoteReplacement(value(reference, owner, step).orElse(name.group()));
            }) : value(found, owner, step).map(text -> "\"" + text + "\"").orElse(found);
            return Matcher.quoteReplacement(value);
        });
        return SUM.matcher(replaced).replaceAll("");
    }

    private Optional<String> value(String reference, String owner, int step) {
        int dot = reference.lastIndexOf('.');
        Map<String, String> known = values.getOrDefault(reference.substring(dot + 1), Map.of());
        String named = dot < 0 ? owner : reference.substring(reference.lastIndexOf('.', dot - 1) + 1, dot);
        String type = dot < 0 && !known.containsKey(owner) && known.size() == 1 ? known.keySet().iterator().next() : named;
        return Optional.ofNullable(known.get(type)).map(code -> evaluate(code, type, step + 1)).flatMap(SourceText::literal);
    }
}
