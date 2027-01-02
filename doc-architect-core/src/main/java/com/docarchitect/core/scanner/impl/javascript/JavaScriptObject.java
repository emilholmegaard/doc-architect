package com.docarchitect.core.scanner.impl.javascript;

import com.docarchitect.core.scanner.base.SourceText;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads object literals, such as the options of a library.
 */
final class JavaScriptObject {

    private static final Pattern ENTRY = Pattern.compile("^(?:([\\w$]+)|[\"'`]([^\"'`]+)[\"'`])\\s*:\\s*(.+)$", Pattern.DOTALL);

    private JavaScriptObject() {
        // Utility class
    }

    /**
     * Returns the values of an object.
     *
     * @param text source code without comments
     * @return values as written by name, or none if the text isn't an object
     */
    static Map<String, String> read(String text) {
        Map<String, String> entries = new LinkedHashMap<>();
        for (String part : content(text, '{')) {
            Matcher entry = ENTRY.matcher(part);
            if (entry.matches()) {
                entries.put(entry.group(1) != null ? entry.group(1) : entry.group(2), entry.group(3).strip());
            }
        }
        return entries;
    }

    /**
     * Returns the values of a list.
     *
     * @param text source code without comments
     * @return values as written, or none if the text isn't a list
     */
    static List<String> list(String text) {
        return content(text, '[');
    }

    private static List<String> content(String text, char bracket) {
        String trimmed = text.strip();
        return trimmed.isEmpty() || trimmed.charAt(0) != bracket ? List.of() : SourceText.arguments(trimmed, 0);
    }

    /**
     * Returns an option that is only a string.
     *
     * @param object result of {@link #read(String)}
     * @param name name of the option
     * @return the text without quotes
     */
    static Optional<String> text(Map<String, String> object, String name) {
        return Optional.ofNullable(object.get(name)).flatMap(SourceText::literal);
    }
}
