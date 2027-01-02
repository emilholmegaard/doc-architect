package com.docarchitect.core.scanner.impl.php;

import com.docarchitect.core.scanner.base.SourceText;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Calls after each other, such as {@code prefix('admin')->middleware('auth')->group(...)}.
 *
 * @param calls the calls in order
 */
record PhpCalls(List<Call> calls) {

    private static final Pattern CALL = Pattern.compile("\\G\\s*(?:->\\s*)?(\\w+)\\s*(\\()");

    /**
     * One call.
     *
     * @param name name of the method
     * @param arguments its arguments as code
     * @param open position of the bracket before the arguments
     * @param close position of the bracket after the arguments
     */
    record Call(String name, List<String> arguments, int open, int close) {

        /** Returns an argument if it is a text. */
        Optional<String> text(int index) {
            return index < arguments.size() ? SourceText.literal(arguments.get(index).strip()) : Optional.empty();
        }

        /** Returns all texts in the arguments, also those in lists. */
        List<String> texts() {
            return TEXT.matcher(String.join(",", arguments)).results().map(match -> match.group(1)).toList();
        }
    }

    private static final Pattern TEXT = Pattern.compile("['\"]([^'\"]*)['\"]");

    /**
     * Reads calls.
     *
     * @param code PHP without comments
     * @param position position of the name of the first method
     * @return the calls up to the end of the statement
     */
    static PhpCalls read(String code, int position) {
        List<Call> calls = new ArrayList<>();
        Matcher call = CALL.matcher(code);
        int next = position;
        while (call.find(next)) {
            int close = SourceText.closing(code, call.start(2));
            if (close < 0) {
                break;
            }
            calls.add(new Call(call.group(1), SourceText.arguments(code, call.start(2)), call.start(2), close));
            next = close + 1;
            if (!code.startsWith("->", next + leadingSpace(code, next))) {
                break;
            }
        }
        return new PhpCalls(calls);
    }

    private static int leadingSpace(String code, int position) {
        int end = position;
        while (end < code.length() && Character.isWhitespace(code.charAt(end))) {
            end++;
        }
        return end - position;
    }

    /** Returns the first call with a name. */
    Optional<Call> call(String name) {
        return calls.stream().filter(call -> call.name().equals(name)).findFirst();
    }
}
