package com.docarchitect.core.scanner.base;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Reads the annotations of types and methods in Java and Kotlin source code.
 *
 * <p>JavaParser can't read Kotlin. Frameworks such as Spring and Micronaut use the same annotations in both
 * languages, so scanners can use this class for both.
 */
public final class JvmAnnotations {

    private static final String MODIFIERS =
        "(?:(?:public|protected|private|internal|abstract|final|open|data|sealed|static|inner|override|suspend"
            + "|default|synchronized|strictfp|inline|operator|lateinit|const|vararg|@\\w+)\\s+)*";
    private static final Pattern PACKAGE = Pattern.compile("^\\s*package\\s+([\\w.]+)", Pattern.MULTILINE);
    private static final Pattern TYPE = Pattern.compile("(?<![\\w.:@])(?:class|@?interface|object|record)\\s+(\\w+)");
    private static final Pattern ANNOTATION = Pattern.compile("@(?:\\w+:)?([\\w.]+)");
    private static final Pattern ONLY_MODIFIERS = Pattern.compile("\\s*" + MODIFIERS + "(?:enum\\s+|annotation\\s+)?");
    private static final Pattern KOTLIN_METHOD =
        Pattern.compile("\\s*" + MODIFIERS + "fun\\s+(?:<[^(]*>\\s*)?(?:[\\w.]+\\.)?(\\w+)\\s*\\(");
    private static final Pattern JAVA_METHOD = Pattern.compile("\\s*" + MODIFIERS + "[\\w.<>\\[\\],?&\\s]*?[\\w>\\]]\\s+(\\w+)\\s*\\(");
    private static final Pattern PROPERTY = Pattern.compile("(?<![\\w.])(?:val|var)\\s+(\\w++)[ \\t]*+(?::\\s*([\\w.]++(?:<[^=\\n{}()]*>)?+\\??+))?+(?!\\s*get\\s*\\()");
    private static final Pattern BEFORE_CONSTRUCTOR = Pattern.compile("\\s*(?:<[^(]*>)?\\s*(?:(?:private|internal|protected|public|constructor|@\\w+)\\s*)*\\(");
    private static final Pattern NAMED_MEMBER = Pattern.compile("^(\\w+)\\s*=(?!=)\\s*");
    private static final Pattern TEXT = Pattern.compile("\"([^\"\\n]*)\"");

    /**
     * An annotation.
     *
     * @param name simple name
     * @param arguments source code of each argument
     */
    public record Annotation(String name, List<String> arguments) {

        /**
         * Returns the texts of a member.
         *
         * @param members names of the member; {@code value} also stands for an argument without a name
         * @return all texts of the first member that is present; a constant is returned as {@code {NAME}}
         */
        public List<String> texts(String... members) {
            return source(members).map(source -> {
                List<String> texts = TEXT.matcher(source).results().map(match -> match.group(1)).toList();
                return !texts.isEmpty() || source.isBlank() ? texts
                    : List.of("{" + source.substring(source.lastIndexOf('.') + 1).trim() + "}");
            }).orElse(List.of());
        }

        /**
         * Returns the source code of a member.
         *
         * @param members names of the member; {@code value} also stands for an argument without a name
         * @return source code of the first member that is present
         */
        public Optional<String> source(String... members) {
            List<String> names = Arrays.asList(members);
            for (String argument : arguments) {
                Matcher named = NAMED_MEMBER.matcher(argument);
                if (named.find()) {
                    if (names.contains(named.group(1))) {
                        return Optional.of(argument.substring(named.end()));
                    }
                } else if (names.contains("value")) {
                    // Kotlin allows several values without a list around them
                    return Optional.of(arguments.stream().filter(other -> !NAMED_MEMBER.matcher(other).find())
                        .collect(Collectors.joining(", ")));
                }
            }
            return Optional.empty();
        }
    }

    /**
     * A method with annotations.
     *
     * @param name method name
     * @param annotations annotations in source order
     */
    public record Method(String name, List<Annotation> annotations) {
    }

    /**
     * A property of a Kotlin class, in its body or in the constructor.
     *
     * @param name name
     * @param type type as written, such as {@code List<Order>?}; null if the code doesn't say it
     * @param annotations annotations in source order
     */
    public record Property(String name, String type, List<Annotation> annotations) {

        /**
         * Returns an annotation of the property.
         *
         * @param names simple names, in order of preference
         * @return the first annotation that the property has
         */
        public Optional<Annotation> annotation(String... names) {
            return find(annotations, names);
        }
    }

    /**
     * A class or interface.
     *
     * @param name simple name
     * @param qualifiedName name with the package
     * @param supertypes simple names of the superclass and the interfaces
     * @param annotations annotations in source order
     * @param methods methods that have annotations
     * @param properties properties of a Kotlin class
     */
    public record Type(
        String name, String qualifiedName, List<String> supertypes, List<Annotation> annotations, List<Method> methods,
        List<Property> properties
    ) {

        /**
         * Returns an annotation of the type.
         *
         * @param names simple names, in order of preference
         * @return the first annotation that the type has
         */
        public Optional<Annotation> annotation(String... names) {
            return find(annotations, names);
        }
    }

    /** Annotations next to each other, in front of one declaration. */
    private record Group(int start, int end, List<Annotation> annotations) {
    }

    private record Declaration(String name, int start, int nameEnd, int bodyStart, int bodyEnd, List<String> supertypes) {
    }

    private JvmAnnotations() {
        // Utility class
    }

    /**
     * Reads the types of a file.
     *
     * @param source Java or Kotlin source code
     * @return types in source order, with nested types
     */
    public static List<Type> read(String source) {
        String text = SourceText.withoutComments(source);
        Matcher packageMatcher = PACKAGE.matcher(text);
        String prefix = packageMatcher.find() ? packageMatcher.group(1) + "." : "";
        List<Group> groups = groups(text);
        List<Declaration> declarations = TYPE.matcher(text).results()
            .map(match -> declaration(text, match.group(1), match.start(), match.end())).toList();

        return declarations.stream().map(type -> {
            List<Annotation> annotations = groups.stream()
                .filter(group -> group.end() <= type.start()
                    && ONLY_MODIFIERS.matcher(text).region(group.end(), type.start()).matches())
                .flatMap(group -> group.annotations().stream()).toList();
            List<Method> methods = groups.stream()
                .filter(group -> innermost(declarations, group.start()).filter(type::equals).isPresent())
                .flatMap(group -> methodName(text, group.end()).stream()
                    .map(name -> new Method(name, group.annotations())))
                .toList();
            return new Type(type.name(), prefix + type.name(), type.supertypes(), annotations, methods, properties(text, type, groups));
        }).toList();
    }

    private static List<Property> properties(String text, Declaration type, List<Group> groups) {
        List<Property> properties = new ArrayList<>();
        Matcher constructor = BEFORE_CONSTRUCTOR.matcher(text).region(type.nameEnd(), text.length());
        if (constructor.lookingAt()) {
            properties.addAll(properties(text, constructor.end() - 1, SourceText.closing(text, constructor.end() - 1), groups));
        }
        if (type.bodyStart() >= 0) {
            properties.addAll(properties(text, type.bodyStart(), type.bodyEnd(), groups));
        }
        return properties;
    }

    /** Returns the properties between two brackets, without those in the blocks and calls between them. */
    private static List<Property> properties(String text, int open, int close, List<Group> groups) {
        List<Property> properties = new ArrayList<>();
        Matcher property = PROPERTY.matcher(text);
        int position = open + 1;
        while (position < close) {
            char c = text.charAt(position);
            if (c == '{' || c == '(' || c == '[') {
                int end = SourceText.closing(text, position);
                position = end < 0 ? close : end + 1;
            } else if (c == '"') {
                position = Math.max(position + 1, SourceText.textEnd(text, position));
            } else if (c == 'v' && property.region(position, close).useTransparentBounds(true).lookingAt()) {
                int start = position;
                List<Annotation> annotations = groups.stream().filter(group -> group.end() <= start
                    && ONLY_MODIFIERS.matcher(text).region(group.end(), start).matches())
                    .flatMap(group -> group.annotations().stream()).toList();
                properties.add(new Property(property.group(1), property.group(2), annotations));
                position = property.end();
            } else {
                position++;
            }
        }
        return properties;
    }

    private static Optional<Annotation> find(List<Annotation> annotations, String... names) {
        return Arrays.stream(names)
            .flatMap(name -> annotations.stream().filter(annotation -> annotation.name().equals(name))).findFirst();
    }

    private static List<Group> groups(String text) {
        List<Group> groups = new ArrayList<>();
        Matcher matcher = ANNOTATION.matcher(text);
        int position = 0;
        while (matcher.find(position)) {
            int start = matcher.start();
            int end;
            List<Annotation> annotations = new ArrayList<>();
            do {
                end = matcher.end();
                List<String> arguments = List.of();
                if (end < text.length() && text.charAt(end) == '(') {
                    arguments = SourceText.arguments(text, end);
                    end = Math.max(end, SourceText.closing(text, end)) + 1;
                }
                annotations.add(new Annotation(matcher.group(1).substring(matcher.group(1).lastIndexOf('.') + 1), arguments));
                position = end;
                while (end < text.length() && Character.isWhitespace(text.charAt(end))) {
                    end++;
                }
            } while (matcher.region(end, text.length()).lookingAt());
            groups.add(new Group(start, position, annotations));
        }
        return groups;
    }

    private static Optional<String> methodName(String text, int position) {
        for (Pattern pattern : List.of(KOTLIN_METHOD, JAVA_METHOD)) {
            Matcher matcher = pattern.matcher(text).region(position, text.length());
            if (matcher.lookingAt()) {
                return Optional.of(matcher.group(1));
            }
        }
        return Optional.empty();
    }

    private static Optional<Declaration> innermost(List<Declaration> types, int position) {
        return types.stream().filter(type -> type.bodyStart() <= position && position < type.bodyEnd())
            .reduce((outer, inner) -> inner);
    }

    private static Declaration declaration(String text, String name, int start, int nameEnd) {
        int body = nameEnd;
        StringBuilder header = new StringBuilder();
        while (body < text.length() && text.charAt(body) != '{') {
            char c = text.charAt(body);
            if (c == '(') {
                int close = SourceText.closing(text, body);
                body = close < 0 ? text.length() : close + 1;
                continue;
            }
            // A Kotlin class doesn't need a body, so the next declaration can come first
            if (c == '@' || c == ';' || c == '}' || header.toString().endsWith("\n\n")) {
                return new Declaration(name, start, nameEnd, -1, -1, supertypes(header.toString()));
            }
            header.append(c);
            body++;
        }
        boolean hasBody = body < text.length() && !TYPE.matcher(header).find() && !header.toString().contains("fun ");
        return new Declaration(name, start, nameEnd, hasBody ? body : -1,
            hasBody ? SourceText.blockEnd(text, body + 1) : -1, supertypes(header.toString()));
    }

    private static List<String> supertypes(String header) {
        String plain = header;
        for (String shorter = plain.replaceAll("<[^<>]*>", ""); !shorter.equals(plain); shorter = plain.replaceAll("<[^<>]*>", "")) {
            plain = shorter;
        }
        return Arrays.stream(plain.split("[,:\\s]+"))
            .map(name -> name.substring(name.lastIndexOf('.') + 1))
            .filter(name -> !name.isEmpty() && Character.isUpperCase(name.charAt(0))).toList();
    }
}
