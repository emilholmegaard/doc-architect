package com.docarchitect.core.scanner.base;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Reads calls in source code of languages with C-like syntax, such as Go, C#, Java and Kotlin.
 *
 * <p>Regular expressions can't match brackets, and they also match comments. This class does that part,
 * so scanners for different languages don't each have their own version.
 */
public final class SourceText {

    private static final Pattern LITERAL = Pattern.compile("[$@]*\"([^\"]*)\"|`([^`]*)`|'([^']*)'");
    private static final String OPENING = "([{";
    private static final String CLOSING = ")]}";

    /**
     * The object that a method is called on.
     *
     * @param name variable or field, for example {@code api.routes.users}
     * @param calls calls between the variable and the method, for example {@code .With(auth)}; empty if there are none
     */
    public record Receiver(String name, String calls) {
    }

    private SourceText() {
        // Utility class
    }

    /**
     * Replaces comments with spaces. All other text keeps its position.
     *
     * @param text source code
     * @return source code of the same length without comments
     */
    public static String withoutComments(String text) {
        StringBuilder result = new StringBuilder(text);
        int position = 0;
        while (position < text.length()) {
            int end = position + 1;
            if (isQuote(text.charAt(position))) {
                end = textEnd(text, position);
            } else if (text.startsWith("//", position) || text.startsWith("/*", position)) {
                boolean block = text.charAt(position + 1) == '*';
                int close = text.indexOf(block ? "*/" : "\n", position + (block ? 2 : 0));
                end = close < 0 ? text.length() : close + (block ? 2 : 0);
                for (int i = position; i < end; i++) {
                    if (text.charAt(i) != '\n') {
                        result.setCharAt(i, ' ');
                    }
                }
            }
            position = end;
        }
        return result.toString();
    }

    /**
     * Finds the bracket that closes another bracket.
     *
     * @param text source code without comments
     * @param open position of the opening bracket
     * @return position of the closing bracket, or -1 if there is none
     */
    public static int closing(String text, int open) {
        int depth = 0;
        for (int i = open; i < text.length(); i++) {
            char c = text.charAt(i);
            if (isQuote(c)) {
                i = textEnd(text, i) - 1;
            } else if (OPENING.indexOf(c) >= 0) {
                depth++;
            } else if (CLOSING.indexOf(c) >= 0 && --depth == 0) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Finds the end of the block that contains a position.
     *
     * @param text source code without comments
     * @param position position in the block, outside strings
     * @return position of the closing bracket of the block, or the length of the text outside blocks
     */
    public static int blockEnd(String text, int position) {
        int depth = 0;
        for (int i = position; i < text.length(); i++) {
            char c = text.charAt(i);
            if (isQuote(c)) {
                i = textEnd(text, i) - 1;
            } else if (c == '{') {
                depth++;
            } else if (c == '}' && --depth < 0) {
                return i;
            }
        }
        return text.length();
    }

    /**
     * Returns the arguments of a call.
     *
     * @param text source code without comments
     * @param open position of the opening bracket
     * @return trimmed arguments; empty if the call has none or doesn't end
     */
    public static List<String> arguments(String text, int open) {
        int close = closing(text, open);
        return close < 0 ? List.of() : split(text.substring(open + 1, close));
    }

    /**
     * Splits text at the commas that aren't in brackets or strings.
     *
     * @param text for example the arguments of a call
     * @return trimmed parts without empty ones
     */
    public static List<String> split(String text) {
        List<String> parts = new ArrayList<>();
        int depth = 0;
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (isQuote(c)) {
                i = textEnd(text, i) - 1;
            } else if (OPENING.indexOf(c) >= 0) {
                depth++;
            } else if (CLOSING.indexOf(c) >= 0) {
                depth--;
            } else if (c == ',' && depth == 0) {
                parts.add(text.substring(start, i).trim());
                start = i + 1;
            }
        }
        parts.add(text.substring(start).trim());
        return parts.stream().filter(part -> !part.isEmpty()).toList();
    }

    /**
     * Returns the value of an expression that is only a string.
     *
     * @param expression for example {@code "/users"}
     * @return the string without quotes, or empty for any other expression
     */
    public static Optional<String> literal(String expression) {
        Matcher matcher = LITERAL.matcher(expression.trim());
        return matcher.matches()
            ? Stream.of(1, 2, 3).map(matcher::group).filter(Objects::nonNull).findFirst() : Optional.empty();
    }

    /**
     * Returns what a method is called on.
     *
     * @param text source code without comments
     * @param dot position of the dot before the method name
     * @return the receiver, or empty if the method isn't called on a variable or on calls that start with one
     */
    public static Optional<Receiver> receiver(String text, int dot) {
        int end = dot;
        int position = dot;
        while (true) {
            int last = skipSpaceBack(text, position);
            if (last < 0) {
                return Optional.empty();
            }
            if (text.charAt(last) != ')') {
                int start = nameStart(text, last + 1);
                return start > last ? Optional.empty()
                    : Optional.of(new Receiver(text.substring(start, last + 1), text.substring(last + 1, end).trim()));
            }
            int open = opening(text, last);
            int method = open < 0 ? -1 : wordStart(text, open);
            int previous = method <= 0 ? -1 : skipSpaceBack(text, method);
            if (previous < 0 || method == open || text.charAt(previous) != '.') {
                return Optional.empty();
            }
            position = previous;
        }
    }

    private static int opening(String text, int close) {
        int depth = 0;
        for (int i = close; i >= 0; i--) {
            char c = text.charAt(i);
            if (c == '"' || c == '`') {
                i = text.lastIndexOf(c, i - 1);
                if (i < 0) {
                    return -1;
                }
            } else if (CLOSING.indexOf(c) >= 0) {
                depth++;
            } else if (OPENING.indexOf(c) >= 0 && --depth == 0) {
                return i;
            }
        }
        return -1;
    }

    private static int skipSpaceBack(String text, int end) {
        int position = end - 1;
        while (position >= 0 && Character.isWhitespace(text.charAt(position))) {
            position--;
        }
        return position;
    }

    private static int wordStart(String text, int end) {
        int start = end;
        while (start > 0 && Character.isJavaIdentifierPart(text.charAt(start - 1))) {
            start--;
        }
        return start;
    }

    private static int nameStart(String text, int end) {
        int start = wordStart(text, end);
        while (start > 1 && start < end && text.charAt(start - 1) == '.' && wordStart(text, start - 1) < start - 1) {
            start = wordStart(text, start - 1);
        }
        return start;
    }

    private static boolean isQuote(char c) {
        return c == '"' || c == '\'' || c == '`';
    }

    /**
     * Returns the position after a text. A text with normal quotes ends at the latest at the end of the line.
     *
     * @param text source code
     * @param start position of the first quote
     * @return position after the last quote
     */
    public static int textEnd(String text, int start) {
        char quote = text.charAt(start);
        if (text.startsWith("\"\"\"", start)) {
            int end = text.indexOf("\"\"\"", start + 3);
            return end < 0 ? text.length() : end + 3;
        }
        if (quote == '`') {
            int end = text.indexOf('`', start + 1);
            return end < 0 ? text.length() : end + 1;
        }
        boolean verbatim = start > 0 && (text.charAt(start - 1) == '@' || text.startsWith("@$", Math.max(0, start - 2)));
        for (int i = start + 1; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\\' && !verbatim) {
                i++;
            } else if (c == quote) {
                return i + 1;
            } else if (c == '\n' && !verbatim) {
                return i;
            }
        }
        return text.length();
    }
}
