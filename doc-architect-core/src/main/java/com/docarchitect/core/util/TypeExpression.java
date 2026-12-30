package com.docarchitect.core.util;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * A type as written in Java, C# or Python source code, such as {@code List<Order>} or {@code list[Order] | None}.
 *
 * <p>Wrappers that don't appear in JSON, such as {@code Task} and {@code ResponseEntity}, are removed.</p>
 *
 * @param name name without package and type arguments
 * @param arguments type arguments
 * @param nullable true if the type allows no value
 */
public record TypeExpression(String name, List<TypeExpression> arguments, boolean nullable) {

    /** Name that arrays such as {@code Order[]} get, so they are handled like lists. */
    public static final String LIST = "List";

    private static final Set<String> COLLECTIONS = Set.of("List", "ArrayList", "LinkedList", "Set", "HashSet", "SortedSet",
        "ISet", "Collection", "Iterable", "IEnumerable", "IAsyncEnumerable", "ICollection", "IList", "IReadOnlyList",
        "IReadOnlyCollection", "Stream", "Flux", "Multi", "list", "set", "frozenset", "Sequence");
    private static final Set<String> MAPS = Set.of("Map", "HashMap", "LinkedHashMap", "TreeMap", "ConcurrentHashMap",
        "Dictionary", "IDictionary", "IReadOnlyDictionary", "dict", "Dict", "Mapping");
    private static final Set<String> WRAPPERS = Set.of("Task", "ValueTask", "ActionResult", "ResponseEntity", "HttpEntity",
        "Mono", "Uni", "CompletableFuture", "CompletionStage", "Callable", "DeferredResult", "Annotated", "Mapped",
        "Awaitable", "RestResponse");
    private static final Set<String> OPTIONAL_WRAPPERS = Set.of("Optional", "Nullable");
    private static final Set<String> NO_VALUE = Set.of("None", "null");

    private static final Pattern ANNOTATION_OR_WILDCARD = Pattern.compile("^(?:@[\\w.]+(?:\\([^)]*\\))?\\s+)+|^\\?\\s+(?:extends|super)\\s+");

    /** Copies the arguments. */
    public TypeExpression {
        Objects.requireNonNull(name, "name must not be null");
        arguments = List.copyOf(arguments);
    }

    /**
     * Reads a type.
     *
     * @param source type as written in the code
     * @return the type. Text that isn't a type gives a type with that text as its name
     */
    public static TypeExpression parse(String source) {
        String text = ANNOTATION_OR_WILDCARD.matcher(source.strip()).replaceAll("").strip();
        List<String> alternatives = new ArrayList<>(split(text, '|'));
        boolean nullable = alternatives.size() > 1 && alternatives.removeIf(NO_VALUE::contains);
        if (alternatives.isEmpty()) {
            return new TypeExpression(text, List.of(), false);
        }
        if (alternatives.size() != 1) {
            return new TypeExpression("Union", alternatives.stream().map(TypeExpression::parse).toList(), nullable);
        }
        text = alternatives.getFirst();
        if (text.endsWith("?") && text.length() > 1) {
            return parse(text.substring(0, text.length() - 1)).asNullable(true);
        }
        if (text.endsWith("[]")) {
            return new TypeExpression(LIST, List.of(parse(text.substring(0, text.length() - 2))), nullable);
        }
        if (text.length() > 1 && text.matches("(?s)([\"']).*\\1")) {
            return parse(text.substring(1, text.length() - 1)).asNullable(nullable);
        }

        int start = firstBracket(text);
        String name = (start < 0 ? text : text.substring(0, start)).strip();
        name = name.substring(name.lastIndexOf('.') + 1);
        List<TypeExpression> arguments = start < 0 ? List.of()
            : split(text.substring(start + 1, Math.max(start + 1, text.length() - 1)), ',').stream()
                .map(TypeExpression::parse).toList();
        if (name.equals("Union")) {
            return union(arguments, nullable);
        }
        if (!arguments.isEmpty() && (WRAPPERS.contains(name) || OPTIONAL_WRAPPERS.contains(name))) {
            return arguments.getFirst().asNullable(nullable || OPTIONAL_WRAPPERS.contains(name));
        }
        return new TypeExpression(name, arguments, nullable);
    }

    private static TypeExpression union(List<TypeExpression> arguments, boolean nullable) {
        List<TypeExpression> types = arguments.stream().filter(type -> !NO_VALUE.contains(type.name())).toList();
        boolean allowsNone = nullable || types.size() < arguments.size();
        return types.size() == 1 ? types.getFirst().asNullable(allowsNone)
            : new TypeExpression("Union", types, allowsNone);
    }

    private TypeExpression asNullable(boolean value) {
        return nullable || !value ? this : new TypeExpression(name, arguments, true);
    }

    private static int firstBracket(String text) {
        for (int index = 0; index < text.length(); index++) {
            if (text.charAt(index) == '<' || text.charAt(index) == '[') {
                return index;
            }
        }
        return -1;
    }

    /**
     * Tells if values are written as a JSON array.
     *
     * @return true for lists, sets and streams
     */
    public boolean isCollection() {
        return COLLECTIONS.contains(name);
    }

    /**
     * Tells if values are written as a JSON object with any keys.
     *
     * @return true for maps and dictionaries
     */
    public boolean isMap() {
        return MAPS.contains(name);
    }

    /**
     * Returns the names of the type and all its arguments, without collections and maps.
     *
     * @return simple names
     */
    public Stream<String> names() {
        return Stream.concat(isCollection() || isMap() ? Stream.empty() : Stream.of(name), arguments.stream().flatMap(TypeExpression::names));
    }

    /**
     * Splits text at a separator that isn't inside brackets or quotes.
     *
     * @param text text to split, such as a parameter list
     * @param separator character between the parts
     * @return parts without surrounding whitespace and without empty parts
     */
    public static List<String> split(String text, char separator) {
        List<String> parts = new ArrayList<>();
        int depth = 0;
        char quote = 0;
        int start = 0;
        for (int index = 0; index < text.length(); index++) {
            char character = text.charAt(index);
            if (quote != 0) {
                quote = character == quote ? 0 : quote;
            } else if (character == '"' || character == '\'') {
                quote = character;
            } else if ("([{<".indexOf(character) >= 0) {
                depth++;
            } else if (")]}>".indexOf(character) >= 0) {
                depth--;
            } else if (character == separator && depth <= 0) {
                parts.add(text.substring(start, index).strip());
                start = index + 1;
            }
        }
        parts.add(text.substring(start).strip());
        parts.removeIf(String::isEmpty);
        return parts;
    }
}
