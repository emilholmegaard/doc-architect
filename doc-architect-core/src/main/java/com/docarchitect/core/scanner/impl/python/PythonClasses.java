package com.docarchitect.core.scanner.impl.python;

import com.docarchitect.core.scanner.base.SourceText;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the classes of a Python file with the assignments in them. Python ends a class by indentation, not with a bracket.
 */
final class PythonClasses {

    private static final Pattern CLASS = Pattern.compile("^class\\s+(\\w+)\\s*(?:\\[[^\\]]*\\]\\s*)?(\\()?");
    private static final Pattern METHOD = Pattern.compile("^(?:async\\s+)?def\\s+(\\w+)");
    private static final Pattern ASSIGNMENT = Pattern.compile("^(\\w+)\\s*(?::[^=]+)?=(?!=)\\s*(.+)", Pattern.DOTALL);

    /**
     * An assignment in the body of a class, such as {@code name = models.CharField(max_length=10)}.
     *
     * @param name variable
     * @param value expression
     */
    record Assignment(String name, String value) {
    }

    /**
     * A field with a type, such as {@code email: str = Field(index=True)}.
     *
     * @param name variable
     * @param type type as written
     * @param value value as written, or an empty text
     */
    record Annotated(String name, String type, String value) {
    }

    /**
     * A method.
     *
     * @param name name
     * @param decorators decorators as written, such as {@code @action(detail=True)}
     */
    record Method(String name, List<String> decorators) {
    }

    /**
     * A class.
     *
     * @param name name
     * @param bases base classes as written, without type parameters and named arguments
     * @param assignments assignments directly in its body, not in methods
     * @param inner classes directly in its body, such as {@code Meta}
     * @param methods methods directly in its body
     * @param annotated fields with a type directly in its body
     */
    record PythonClass(String name, List<String> bases, List<Assignment> assignments, List<PythonClass> inner,
                       List<Method> methods, List<Annotated> annotated) {
    }

    private record Line(int indent, String text) {
    }

    private record Open(int indent, PythonClass type) {
    }

    private PythonClasses() {
        // Utility class
    }

    /**
     * Reads a file.
     *
     * @param source Python code
     * @return classes at the top level, and in conditions and functions
     */
    static List<PythonClass> read(String source) {
        List<PythonClass> result = new ArrayList<>();
        // Blocks around the current line. The type is null for methods, conditions and loops.
        Deque<Open> blocks = new ArrayDeque<>();
        List<String> decorators = new ArrayList<>();
        for (Line line : lines(source)) {
            if (line.text().startsWith("@")) {
                decorators.add(line.text());
                continue;
            }
            List<String> above = List.copyOf(decorators);
            decorators.clear();
            while (!blocks.isEmpty() && blocks.peek().indent() >= line.indent()) {
                blocks.pop();
            }
            PythonClass around = blocks.isEmpty() ? null : blocks.peek().type();
            Matcher type = CLASS.matcher(line.text());
            Matcher method = METHOD.matcher(line.text());
            if (around != null && method.find()) {
                around.methods().add(new Method(method.group(1), above));
            }
            if (type.find()) {
                PythonClass found = new PythonClass(type.group(1), type.group(2) == null ? List.of() : bases(line.text(), type.start(2)),
                    new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
                (around == null ? result : around.inner()).add(found);
                blocks.push(new Open(line.indent(), found));
            } else if (line.text().endsWith(":")) {
                blocks.push(new Open(line.indent(), null));
            } else if (around != null) {
                annotated(line.text()).ifPresent(around.annotated()::add);
                Matcher assignment = ASSIGNMENT.matcher(line.text());
                if (assignment.find()) {
                    around.assignments().add(new Assignment(assignment.group(1), assignment.group(2).trim()));
                }
            }
        }
        return result;
    }

    private static Optional<Annotated> annotated(String text) {
        Matcher field = Pattern.compile("^(\\w+)\\s*:\\s*(?=\\S)").matcher(text);
        if (!field.find()) {
            return Optional.empty();
        }
        int depth = 0;
        for (int i = field.end(); i < text.length(); i++) {
            char c = text.charAt(i);
            depth += "([{".indexOf(c) >= 0 ? 1 : ")]}".indexOf(c) >= 0 ? -1 : 0;
            if (c == '=' && depth == 0) {
                return Optional.of(new Annotated(field.group(1), text.substring(field.end(), i).strip(), text.substring(i + 1).strip()));
            }
        }
        return Optional.of(new Annotated(field.group(1), text.substring(field.end()).strip(), ""));
    }

    /**
     * Returns the statements of a file. Those over several lines are joined, and comments are left out.
     *
     * @param source Python code
     * @return statements in order, without indentation
     */
    static List<String> statements(String source) {
        return lines(source).stream().map(Line::text).toList();
    }

    private static List<String> bases(String text, int open) {
        return SourceText.arguments(text, open).stream().filter(base -> !base.contains("="))
            .map(base -> base.replaceFirst("\\s*\\[.*", "")).toList();
    }

    /** Joins lines that belong together, and leaves out comments and the content of texts over several lines. */
    private static List<Line> lines(String source) {
        List<Line> result = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        int indent = 0;
        int depth = 0;
        int i = 0;
        boolean atStart = true;
        while (i < source.length()) {
            char c = source.charAt(i);
            if (atStart && depth == 0 && (c == ' ' || c == '\t')) {
                indent += c == '\t' ? 8 : 1;
                i++;
                continue;
            }
            if (c == '\n' && depth == 0) {
                if (!text.toString().isBlank()) {
                    result.add(new Line(indent, text.toString().strip()));
                }
                text.setLength(0);
                indent = 0;
                atStart = true;
                i++;
                continue;
            }
            atStart = false;
            if (c == '#') {
                int end = source.indexOf('\n', i);
                i = end < 0 ? source.length() : end;
            } else if (c == '\\' && i + 1 < source.length() && (source.charAt(i + 1) == '\n' || source.charAt(i + 1) == '\r')) {
                i = source.indexOf('\n', i) < 0 ? source.length() : source.indexOf('\n', i) + 1;
                text.append(' ');
            } else if (source.startsWith("\"\"\"", i) || source.startsWith("'''", i)) {
                int end = source.indexOf(source.substring(i, i + 3), i + 3);
                i = end < 0 ? source.length() : end + 3;
                text.append("\"\"");
            } else if (c == '"' || c == '\'') {
                int end = i + 1;
                while (end < source.length() && source.charAt(end) != c && source.charAt(end) != '\n') {
                    end += source.charAt(end) == '\\' ? 2 : 1;
                }
                end = Math.min(source.length(), end + 1);
                text.append(source, i, end);
                i = end;
            } else {
                depth += "([{".indexOf(c) >= 0 ? 1 : ")]}".indexOf(c) >= 0 && depth > 0 ? -1 : 0;
                text.append(c);
                i++;
            }
        }
        if (!text.toString().isBlank()) {
            result.add(new Line(indent, text.toString().strip()));
        }
        return result;
    }
}
