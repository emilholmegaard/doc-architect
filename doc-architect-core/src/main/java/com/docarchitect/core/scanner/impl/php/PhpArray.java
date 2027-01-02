package com.docarchitect.core.scanner.impl.php;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The array that a PHP configuration file returns.
 *
 * <p>Entries are nested arrays or the text of an expression. Nothing is executed.</p>
 */
final class PhpArray {

    private static final Pattern RETURN = Pattern.compile("\\breturn\\s*(?=\\[)");
    private static final Pattern COMMENT_OR_STRING =
        Pattern.compile("'(?:\\\\.|[^'\\\\])*+'|\"(?:\\\\.|[^\"\\\\])*+\"|/\\*.*?\\*/|(?://|#(?!\\[))[^\\r\\n]*", Pattern.DOTALL);
    private static final Pattern ENV =
        Pattern.compile("^(?:\\(\\w+\\)\\s*)?env\\(\\s*['\"](\\w+)['\"]\\s*(?:,\\s*(.*?))?,?\\s*\\)$", Pattern.DOTALL);
    private static final Pattern QUOTED = Pattern.compile("^(['\"])([^'\"]*)\\1$");

    private final Map<String, Object> entries = new LinkedHashMap<>();

    private PhpArray() {
    }

    /** Reads the first array that the file returns. Returns an empty array if there is none. */
    static PhpArray parse(String content) {
        String code = withoutComments(content);
        Matcher matcher = RETURN.matcher(code);
        return matcher.find() ? new Parser(code, matcher.end()).array() : new PhpArray();
    }

    static String withoutComments(String content) {
        return COMMENT_OR_STRING.matcher(content).replaceAll(match ->
            Matcher.quoteReplacement(match.group().startsWith("'") || match.group().startsWith("\"") ? match.group() : " "));
    }

    /** Returns a nested array, which is empty if the key is missing. */
    PhpArray array(String key) {
        return entries.get(key) instanceof PhpArray array ? array : new PhpArray();
    }

    /** Returns the text of an expression, or an empty text. */
    String expression(String key) {
        return entries.get(key) instanceof String text ? text : "";
    }

    Iterable<String> keys() {
        return entries.keySet();
    }

    boolean isArray(String key) {
        return entries.get(key) instanceof PhpArray;
    }

    /** Calls the consumer with the key and text of each expression, also in nested arrays. */
    void forEachExpression(BiConsumer<String, String> consumer) {
        entries.forEach((key, value) -> {
            if (value instanceof PhpArray array) {
                array.forEachExpression(consumer);
            } else {
                consumer.accept(key, (String) value);
            }
        });
    }

    /** Returns the text in an expression: the default of a variable, or a text in quotes. */
    static Optional<String> value(String expression) {
        Matcher env = ENV.matcher(expression.strip());
        if (env.matches()) {
            return env.group(2) == null ? Optional.empty() : value(env.group(2));
        }
        Matcher quoted = QUOTED.matcher(expression.strip());
        return quoted.matches() && !quoted.group(2).isBlank() ? Optional.of(quoted.group(2)) : Optional.empty();
    }

    /** Returns the name of the environment variable that an expression reads. */
    static Optional<String> variable(String expression) {
        Matcher env = ENV.matcher(expression.strip());
        return env.matches() ? Optional.of(env.group(1)) : Optional.empty();
    }

    /** Reads arrays one character at a time, because they contain each other. */
    private static final class Parser {
        private final String code;
        private int position;

        private Parser(String code, int position) {
            this.code = code;
            this.position = position;
        }

        private PhpArray array() {
            PhpArray array = new PhpArray();
            position++;
            String key = null;
            while (position < code.length()) {
                skipSpaces();
                if (position >= code.length() || code.charAt(position) == ']') {
                    position++;
                    return array;
                }
                int start = position;
                Object value = code.charAt(position) == '[' ? array() : null;
                String rest = expression();
                if (value == null || !rest.isBlank()) {
                    value = code.substring(start, position).strip();
                }
                if (code.startsWith("=>", position)) {
                    key = value(value.toString()).orElse(value.toString());
                    position += 2;
                    continue;
                }
                if (!"".equals(value)) {
                    array.entries.put(key == null ? String.valueOf(array.entries.size()) : key, value);
                }
                key = null;
                if (position < code.length() && code.charAt(position) == ',') {
                    position++;
                }
            }
            return array;
        }

        /** Moves to the end of an expression: a comma, an arrow or the end of the array. */
        private String expression() {
            int start = position;
            int depth = 0;
            boolean isFunction = false;
            while (position < code.length()) {
                char character = code.charAt(position);
                if (character == '\'' || character == '"') {
                    skipString(character);
                    continue;
                }
                if (code.startsWith("fn", position) && code.substring(start, position).isBlank()) {
                    isFunction = true;
                }
                if (depth == 0 && (character == ',' || character == ']' || !isFunction && code.startsWith("=>", position))) {
                    break;
                }
                if (character == '(' || character == '[' || character == '{') {
                    depth++;
                } else if (character == ')' || character == ']' || character == '}') {
                    depth--;
                }
                position++;
            }
            return code.substring(start, position);
        }

        private void skipString(char quote) {
            position++;
            while (position < code.length() && code.charAt(position) != quote) {
                position += code.charAt(position) == '\\' ? 2 : 1;
            }
            position++;
        }

        private void skipSpaces() {
            while (position < code.length() && Character.isWhitespace(code.charAt(position))) {
                position++;
            }
        }
    }
}
