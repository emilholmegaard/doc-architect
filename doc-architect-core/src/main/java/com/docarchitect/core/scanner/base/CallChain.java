package com.docarchitect.core.scanner.base;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Calls on the result of each other, such as {@code field.String("email").Unique()} or {@code t.string('email').notNullable()}.
 *
 * @param calls calls in order
 * @param end position after the last one
 */
public record CallChain(List<Call> calls, int end) {

    /**
     * A call.
     *
     * @param name name of the method
     * @param arguments arguments as written
     */
    public record Call(String name, List<String> arguments) {

        /**
         * Returns an argument that is only a string.
         *
         * @param index position, from 0
         * @return the text without quotes
         */
        public Optional<String> text(int index) {
            return index < arguments.size() ? SourceText.literal(arguments.get(index)) : Optional.empty();
        }
    }

    /**
     * Reads calls. There can be spaces and line breaks around the dots.
     *
     * @param text source code without comments
     * @param start position of the name of the first method
     * @return the calls, without any if there is no call at this position
     */
    public static CallChain read(String text, int start) {
        List<Call> calls = new ArrayList<>();
        int end = start;
        int position = start;
        while (true) {
            int nameEnd = position;
            while (nameEnd < text.length() && Character.isJavaIdentifierPart(text.charAt(nameEnd))) {
                nameEnd++;
            }
            int open = skipSpace(text, nameEnd);
            int close = nameEnd == position || open >= text.length() || text.charAt(open) != '(' ? -1 : SourceText.closing(text, open);
            if (close < 0) {
                return new CallChain(List.copyOf(calls), end);
            }
            calls.add(new Call(text.substring(position, nameEnd), SourceText.split(text.substring(open + 1, close))));
            end = close + 1;
            int dot = skipSpace(text, end);
            if (dot >= text.length() || text.charAt(dot) != '.') {
                return new CallChain(List.copyOf(calls), end);
            }
            position = skipSpace(text, dot + 1);
        }
    }

    /**
     * Finds the first call of a method.
     *
     * @param name name of the method
     * @return the call
     */
    public Optional<Call> call(String name) {
        return calls.stream().filter(call -> call.name().equals(name)).findFirst();
    }

    private static int skipSpace(String text, int start) {
        int position = start;
        while (position < text.length() && Character.isWhitespace(text.charAt(position))) {
            position++;
        }
        return position;
    }
}
