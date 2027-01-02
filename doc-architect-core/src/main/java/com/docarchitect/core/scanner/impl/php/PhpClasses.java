package com.docarchitect.core.scanner.impl.php;

import com.docarchitect.core.scanner.base.SourceText;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Reads the classes of a PHP file with what stands above their members: attributes such as
 * {@code #[Route(path: '/users')]}, and annotations in comments such as {@code @Route("/users")}.
 */
final class PhpClasses {

    private static final Pattern NAMESPACE = Pattern.compile("^\\s*namespace\\s+([\\w\\\\]+)", Pattern.MULTILINE);
    private static final Pattern USE = Pattern.compile("^\\s*use\\s+([\\w\\\\][\\w\\\\,\\s]*?)\\s*[;{]", Pattern.MULTILINE);
    private static final Pattern DECLARATION = Pattern.compile(
        "(?<![\\w:$>])(?:(class|trait|interface|enum)\\s+(?!extends\\b|implements\\b)(\\w+)([^{;(]*)"
            + "|function\\s+&?\\s*(\\w+)\\s*\\("
            + "|(?:public|protected|private|var|readonly)\\s+(?:(?:public|protected|private|static|readonly|final)\\s+)*([?\\w\\\\|]+\\s+)?\\$(\\w+))");
    private static final Pattern PARENT = Pattern.compile("\\bextends\\s+([\\w\\\\]+)");
    private static final Pattern ANNOTATION = Pattern.compile("(?<![\\w.@])@([\\w\\\\]+)[ \\t]*(\\()?");
    private static final Pattern ATTRIBUTE = Pattern.compile("^([\\w\\\\]+)\\s*(\\()?");
    private static final Pattern NAMED = Pattern.compile("^(\\w+)\\s*(?::(?!:)|=(?![=>]))\\s*", Pattern.DOTALL);

    /**
     * An attribute or annotation.
     *
     * @param name last part of its name, such as {@code Route}
     * @param arguments its arguments as written
     */
    record Annotation(String name, List<String> arguments) {

        /** Returns the expression of an argument with a name. */
        Optional<String> named(String name) {
            return arguments.stream().map(NAMED::matcher).filter(match -> match.find() && match.group(1).equals(name))
                .map(match -> match.replaceFirst("").strip()).findFirst();
        }

        /** Returns the expression of an argument, which code can also give as the first one without a name. */
        Optional<String> first(String name) {
            return named(name).or(() -> arguments.stream().limit(1).filter(argument -> !NAMED.matcher(argument).find()).findFirst());
        }

        /** Returns an argument with a name if it is a text. */
        Optional<String> text(String name) {
            return named(name).flatMap(SourceText::literal);
        }
    }

    /**
     * A method or property.
     *
     * @param name name without the dollar sign
     * @param type type of a property, or null
     * @param isMethod false for a property
     * @param annotations what stands above it
     */
    record Member(String name, String type, boolean isMethod, List<Annotation> annotations) {

        /** Returns the first annotation with one of these names. */
        Optional<Annotation> annotation(String... names) {
            return find(annotations, names);
        }
    }

    /**
     * A class or trait.
     *
     * @param name name
     * @param namespace namespace, or an empty text
     * @param parent full name of the class that it extends, or null
     * @param traits full names of its traits
     * @param imports full names by the names that the file uses
     * @param annotations what stands above it
     * @param members methods and properties
     */
    record PhpClass(String name, String namespace, String parent, List<String> traits, Map<String, String> imports,
                    List<Annotation> annotations, List<Member> members) {

        /** Returns the name with its namespace. */
        String fullName() {
            return namespace.isEmpty() ? name : namespace + "\\" + name;
        }

        /** Returns the first annotation with one of these names. */
        Optional<Annotation> annotation(String... names) {
            return find(annotations, names);
        }

        /** Returns the full name of a class that this one refers to, such as {@code User::class}. */
        String resolve(String reference) {
            return PhpClasses.resolve(reference, namespace, imports);
        }
    }

    private record Found(int position, Annotation annotation) {
    }

    private PhpClasses() {
        // Utility class
    }

    /**
     * Reads a file.
     *
     * @param source PHP code
     * @return its classes and traits in order
     */
    static List<PhpClass> read(String source) {
        List<Found> annotations = new ArrayList<>();
        String code = plain(source, annotations);
        Matcher space = NAMESPACE.matcher(code);
        String namespace = space.find() ? space.group(1) : "";

        List<PhpClass> classes = new ArrayList<>();
        Map<String, String> imports = new HashMap<>();
        int position = 0;
        int next = 0;
        Matcher declaration = DECLARATION.matcher(code);
        while (declaration.find()) {
            uses(code.substring(position, declaration.start()), classes, namespace, imports);
            position = declaration.end();
            List<Annotation> above = new ArrayList<>();
            while (next < annotations.size() && annotations.get(next).position() < declaration.start()) {
                above.add(annotations.get(next++).annotation());
            }
            if (declaration.group(2) != null) {
                Matcher parent = PARENT.matcher(declaration.group(3));
                classes.add(new PhpClass(declaration.group(2), namespace,
                    parent.find() ? resolve(parent.group(1), namespace, imports) : null, new ArrayList<>(), imports, above, new ArrayList<>()));
            } else if (!classes.isEmpty()) {
                boolean isMethod = declaration.group(4) != null;
                String type = declaration.group(5) == null ? null : declaration.group(5).strip();
                classes.getLast().members().add(new Member(isMethod ? declaration.group(4) : declaration.group(6), type, isMethod, above));
            }
        }
        uses(code.substring(position), classes, namespace, imports);
        return classes;
    }

    private static void uses(String code, List<PhpClass> classes, String namespace, Map<String, String> imports) {
        Matcher use = USE.matcher(code);
        while (use.find()) {
            for (String part : use.group(1).split(",")) {
                String[] words = part.strip().split("\\s+as\\s+");
                if (classes.isEmpty()) {
                    imports.put(lastPart(words[words.length - 1]), words[0].replaceFirst("^\\\\", ""));
                } else {
                    classes.getLast().traits().add(resolve(words[0], namespace, imports));
                }
            }
        }
    }

    private static String resolve(String reference, String namespace, Map<String, String> imports) {
        String name = reference.replaceFirst("::class$", "").replaceAll("^\\?|['\"]", "").strip();
        if (name.startsWith("\\")) {
            return name.substring(1);
        }
        int slash = name.indexOf('\\');
        String start = slash < 0 ? name : name.substring(0, slash);
        if (imports.containsKey(start)) {
            return imports.get(start) + name.substring(start.length());
        }
        return slash >= 0 || namespace.isEmpty() ? name : namespace + "\\" + name;
    }

    /** Replaces comments, attributes and the content of texts with spaces, and collects the annotations in them. */
    private static String plain(String source, List<Found> annotations) {
        StringBuilder code = new StringBuilder(source);
        int position = 0;
        while (position < source.length()) {
            char c = source.charAt(position);
            int end = position + 1;
            if (c == '\'' || c == '"') {
                end = textEnd(source, position);
            } else if (source.startsWith("#[", position)) {
                int close = SourceText.closing(source, position + 1);
                end = close < 0 ? end : close + 1;
                for (String attribute : SourceText.arguments(source, position + 1)) {
                    Matcher matcher = ATTRIBUTE.matcher(attribute);
                    if (matcher.find()) {
                        add(annotations, position, matcher, attribute);
                    }
                }
            } else if (source.startsWith("/*", position)) {
                int close = source.indexOf("*/", position + 2);
                end = close < 0 ? source.length() : close + 2;
                // Only the lines of the comment, without the stars in front of them
                String comment = source.substring(position, end).replaceAll("(?m)^[ \\t]*\\*(?!/)", "");
                Matcher matcher = ANNOTATION.matcher(comment);
                int next = 0;
                while (matcher.find(next)) {
                    add(annotations, position, matcher, comment);
                    next = matcher.group(2) == null ? matcher.end() : Math.max(matcher.end(), SourceText.closing(comment, matcher.start(2)));
                }
            } else if (c == '#' || source.startsWith("//", position)) {
                int line = source.indexOf('\n', position);
                end = line < 0 ? source.length() : line;
            } else {
                position++;
                continue;
            }
            for (int i = position; i < end; i++) {
                if (code.charAt(i) != '\n') {
                    code.setCharAt(i, ' ');
                }
            }
            position = end;
        }
        return code.toString();
    }

    private static void add(List<Found> annotations, int position, Matcher match, String text) {
        annotations.add(new Found(position, new Annotation(lastPart(match.group(1)),
            match.group(2) == null ? List.of() : SourceText.arguments(text, match.start(2)))));
    }

    private static int textEnd(String source, int start) {
        int end = start + 1;
        while (end < source.length() && source.charAt(end) != source.charAt(start)) {
            end += source.charAt(end) == '\\' ? 2 : 1;
        }
        return Math.min(source.length(), end + 1);
    }

    private static Optional<Annotation> find(List<Annotation> annotations, String... names) {
        return Stream.of(names).flatMap(name -> annotations.stream().filter(annotation -> annotation.name().equals(name))).findFirst();
    }

    /**
     * Returns the texts in a list, such as {@code ['GET', 'POST']} or {@code {"GET", "POST"}}, or in a map.
     *
     * @param expression a list, a map or one text
     * @return the values that are texts
     */
    static List<String> texts(String expression) {
        List<String> items = expression.startsWith("[") || expression.startsWith("{")
            ? SourceText.arguments(expression, 0) : List.of(expression);
        return items.stream().map(item -> Arrays.stream(item.split("=>|(?<=['\"])\\s*=")).reduce((key, value) -> value).orElse(item))
            .flatMap(item -> SourceText.literal(item).stream()).toList();
    }

    private static String lastPart(String name) {
        return name.substring(name.lastIndexOf('\\') + 1);
    }
}
