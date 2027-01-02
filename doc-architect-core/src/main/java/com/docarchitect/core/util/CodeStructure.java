package com.docarchitect.core.util;

import com.docarchitect.core.model.CodeType;
import com.docarchitect.core.model.CodeType.Member;
import com.docarchitect.core.model.Component;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.base.SourceText;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Reads classes, their members and how they use each other, in the same way for all languages.
 *
 * <p>The scanners look for frameworks and only parse the files they need. This reads all code, so it doesn't build syntax
 * trees: the declarations and the brackets around them are enough for a diagram.</p>
 */
public final class CodeStructure {

    private static final int MAX_FILE_SIZE = 500_000;
    private static final int MAX_MEMBERS = 40;
    private static final int MAX_USES = 25;
    private static final int MAX_TYPE_LENGTH = 60;
    private static final Pattern FILES = Pattern.compile(".*\\.(java|kt|cs|ts|tsx|js|jsx|mjs|php|go|py|rb)");
    private static final Pattern DECLARATION = Pattern.compile(
        "(?<![\\w:$>.@])(enum class|data class|class|interface|enum|record|trait|struct|object)\\s+(?!extends\\b|implements\\b)([A-Z]\\w*)");
    private static final Pattern GO_TYPE = Pattern.compile("^type\\s+(\\w+)(?:\\[[^\\]]*])?\\s+(struct|interface)\\s*(?=\\{)", Pattern.MULTILINE);
    private static final Pattern GO_METHOD = Pattern.compile("^func\\s+\\(\\s*\\w*\\s*\\*?(\\w+)[^)]*\\)\\s+(\\w+)\\s*\\(", Pattern.MULTILINE);
    private static final Pattern PYTHON_TYPE = Pattern.compile("^([ \\t]*)class\\s+(\\w+)\\s*(?:\\(([^)]*)\\))?\\s*:", Pattern.MULTILINE);
    private static final Pattern RUBY_TYPE = Pattern.compile("^([ \\t]*)class\\s+([A-Z][\\w:]*)(?:\\s*<\\s*([\\w:]+))?", Pattern.MULTILINE);
    private static final Pattern RUBY_FIELD = Pattern.compile(
        "^\\s*(belongs_to|has_many|has_one|has_and_belongs_to_many|attr_accessor|attr_reader|field|embeds_many|embeds_one)\\s+(:\\w+(?:\\s*,\\s*:\\w+(?!\\s*=>))*)", Pattern.MULTILINE);
    private static final Pattern RUBY_METHOD = Pattern.compile("^\\s*def\\s+((?:self\\.)?[\\w?!=]+)", Pattern.MULTILINE);
    private static final Pattern PYTHON_METHOD = Pattern.compile("^([ \\t]+)(?:async\\s+)?def\\s+(\\w+)\\s*\\(", Pattern.MULTILINE);
    private static final Pattern PYTHON_FIELD = Pattern.compile("^([ \\t]+)(\\w+)\\s*(?::\\s*([^=\\n]+))?(?:=\\s*([\\w.]*).*)?$", Pattern.MULTILINE);
    private static final Pattern PYTHON_SELF = Pattern.compile("^\\s+self\\.(\\w+)\\s*(?::\\s*([^=\\n]+))?=\\s*([A-Z]\\w*)?", Pattern.MULTILINE);
    private static final String MODIFIERS = "(?:public|protected|private|internal|static|final|abstract|readonly|override|virtual|async|sealed|partial|const|var|val|lateinit|open|suspend"
        + "|inline|required|declare|new|synchronized|transient|volatile|default|extern|unsafe|function|fun|event|get|set|operator|data|tailrec|native)";
    private static final Pattern MODIFIER = Pattern.compile("^(?:" + MODIFIERS + "\\s+)+");
    private static final Pattern NAME = Pattern.compile("[$#&]?([A-Za-z_]\\w*)");
    private static final Pattern STATEMENT = Pattern.compile("^(?:return|if|for|while|switch|throw|case|import|package|using|goto|else|try|super|this|use|yield|await)\\b.*", Pattern.DOTALL);
    private static final Pattern TYPE_NAME = Pattern.compile("(?<![\\w])[A-Z]\\w*(?:::[A-Z]\\w*)*");

    private enum Style {
        /** Type before the name, such as Java, C# and PHP. */
        TYPE_FIRST,
        /** Type after a colon, such as TypeScript and Kotlin. */
        TYPE_LAST
    }

    private record Draft(String name, String kind, String file, int line, List<String> parents, Set<String> words,
                         List<Member> fields, List<Member> methods) {
    }

    private CodeStructure() {
        // Utility class
    }

    /**
     * Reads all types that are part of the running system.
     *
     * @param context gives the files of the project
     * @param containers containers with the directories of their code
     * @return types, sorted by ID
     */
    public static List<CodeType> read(ScanContext context, List<Component> containers) {
        Path root = context.rootPath().toAbsolutePath().normalize();
        List<Draft> drafts = context.findFiles("**/*").filter(file -> FILES.matcher(file.getFileName().toString()).matches())
            .toList().parallelStream().flatMap(file -> {
                String path = root.relativize(file.toAbsolutePath().normalize()).toString().replace('\\', '/');
                return SupportFiles.matches(path) || path.contains(".min.") || path.endsWith(".d.ts") ? Stream.empty() : types(path, readFile(file)).stream();
            }).toList();
        return link(drafts, containers);
    }

    /**
     * Reads the types in one file.
     *
     * @param path path, whose extension says the language
     * @param source content of the file
     * @return types that only know the other types in this file
     */
    public static List<CodeType> read(String path, String source) {
        return link(types(path, source), List.of());
    }

    private static List<CodeType> link(List<Draft> drafts, List<Component> containers) {
        Map<String, List<Draft>> byName = drafts.stream().collect(Collectors.groupingBy(Draft::name));
        Map<Draft, String> ids = new java.util.IdentityHashMap<>();
        Map<String, String> containerOf = new HashMap<>();
        Set<String> taken = new java.util.HashSet<>();
        for (Draft draft : drafts) {
            String id = byName.get(draft.name()).size() == 1 ? draft.name() : draft.name() + " (" + draft.file() + ")";
            ids.put(draft, taken.add(id) ? id : id + ":" + draft.line());
            containerOf.computeIfAbsent(draft.file(), file -> container(file, containers));
        }
        return drafts.stream().map(draft -> {
            List<String> parents = draft.parents().stream().map(name -> {
                Draft found = find(byName, name, draft, containerOf);
                return found == null || found == draft ? name : ids.get(found);
            }).distinct().toList();
            List<String> uses = draft.words().stream().map(name -> find(byName, name, draft, containerOf))
                .filter(found -> found != null && found != draft).map(ids::get).filter(id -> !parents.contains(id)).distinct().limit(MAX_USES).toList();
            return new CodeType(ids.get(draft), draft.name(), draft.kind(), containerOf.get(draft.file()), draft.file(), draft.line(), parents, uses,
                draft.fields().stream().distinct().limit(MAX_MEMBERS).toList(), draft.methods().stream().distinct().limit(MAX_MEMBERS).toList());
        }).sorted(Comparator.comparing(CodeType::id)).toList();
    }

    /** Several services can have a type with the same name. Then it is the one in the same service. */
    private static Draft find(Map<String, List<Draft>> byName, String name, Draft user, Map<String, String> containerOf) {
        List<Draft> all = byName.getOrDefault(name, List.of());
        if (all.size() == 1) {
            return all.getFirst();
        }
        List<Draft> near = all.stream().filter(draft -> draft.file().equals(user.file())).toList();
        if (near.isEmpty()) {
            near = all.stream().filter(draft -> containerOf.get(draft.file()) != null
                && containerOf.get(draft.file()).equals(containerOf.get(user.file()))).toList();
        }
        return near.size() == 1 ? near.getFirst() : null;
    }

    private static String container(String file, List<Component> containers) {
        return containers.stream().filter(container -> container.repository() != null)
            .filter(container -> container.repository().equals(".") || file.startsWith(container.repository() + "/"))
            .max(Comparator.comparingInt((Component container) -> container.repository().equals(".") ? 0 : container.repository().length())
                .thenComparing(container -> container.metadata().containsKey("entryPoint"))
                .thenComparing(Component::id, Comparator.reverseOrder())).map(Component::id).orElse("");
    }

    private static List<Draft> types(String path, String source) {
        String extension = path.substring(path.lastIndexOf('.') + 1);
        return switch (extension) {
            case "py" -> python(path, source);
            case "rb" -> ruby(path, source);
            case "go" -> go(path, plain(source));
            case "kt", "ts", "tsx", "js", "jsx", "mjs" -> brackets(path, plain(source), Style.TYPE_LAST);
            default -> brackets(path, plain(source), Style.TYPE_FIRST);
        };
    }

    // ==================== Languages with brackets ====================

    private static List<Draft> brackets(String path, String code, Style style) {
        List<Draft> types = new ArrayList<>();
        Matcher declaration = DECLARATION.matcher(code);
        while (declaration.find()) {
            List<Member> fields = new ArrayList<>();
            List<Member> methods = new ArrayList<>();
            int position = skipGenerics(code, declaration.end());
            int next = skipSpace(code, position);
            Set<String> words = new LinkedHashSet<>();
            if (next < code.length() && code.charAt(next) == '(') {
                // Records and Kotlin classes have their fields in front of the body
                int close = SourceText.closing(code, next);
                if (close < 0) {
                    continue;
                }
                SourceText.arguments(code, next).forEach(parameter -> field(parameter, style).ifPresent(fields::add));
                position = close + 1;
                addWords(words, code.substring(next, close));
            }
            int end = headerEnd(code, position, path.endsWith(".kt"));
            String header = code.substring(position, end);
            int close = end < code.length() && code.charAt(end) == '{' ? SourceText.closing(code, end) : end;
            if (close < 0) {
                close = code.length();
            }
            if (close > end) {
                String body = code.substring(end + 1, close);
                addWords(words, body);
                members(body, declaration.group(2), style, declaration.group(1).startsWith("enum"), path.endsWith(".php") || path.endsWith(".java") || path.endsWith(".cs"), fields, methods);
            }
            types.add(new Draft(declaration.group(2), declaration.group(1), path, line(code, declaration.start()), parents(header), words, fields, methods));
        }
        return types;
    }

    private static int headerEnd(String code, int start, boolean endsAtLine) {
        int depth = 0;
        for (int i = start; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
            } else if (depth == 0 && (c == '{' || c == ';')) {
                return i;
            } else if (endsAtLine && depth == 0 && c == '\n' && i > start) {
                int next = skipSpace(code, i);
                if (next >= code.length() || ":,{".indexOf(code.charAt(next)) < 0 && !code.substring(start, i).stripTrailing().matches("(?s).*[:,]")) {
                    return i;
                }
            }
        }
        return code.length();
    }

    private static List<String> parents(String header) {
        String text = header.replaceAll("\\bwhere\\b[\\s\\S]*", "").replaceAll("<[^<>]*(?:<[^<>]*>)?[^<>]*>", "").replaceAll("\\([^)]*\\)", "");
        Matcher start = Pattern.compile("\\b(?:extends|implements|with)\\b|:").matcher(text);
        return !start.find() ? List.of() : Stream.of(text.substring(start.start()).split("\\b(?:extends|implements|with|by)\\b|[:,]"))
            .map(String::strip).map(name -> name.replaceAll("\\s.*", "")).map(name -> name.substring(Math.max(name.lastIndexOf('.'), name.lastIndexOf('\\')) + 1))
            .filter(name -> name.matches("[A-Z]\\w*")).distinct().toList();
    }

    /** Reads the members of a type, without the content of its methods. */
    private static void members(String body, String type, Style style, boolean isEnum, boolean needsSemicolon, List<Member> fields, List<Member> methods) {
        int start = 0;
        int depth = 0;
        for (int i = 0; i <= body.length(); i++) {
            char c = i == body.length() ? ';' : body.charAt(i);
            if (c == '(' || c == '[') {
                depth++;
            } else if (c == ')' || c == ']') {
                depth--;
            } else if (depth <= 0 && (c == ';' || c == '{' || c == '}' || c == '\n' && !needsSemicolon || c == '=' && !isArrow(body, i))) {
                member(body.substring(Math.min(start, i), i), type, style, fields, methods);
                depth = 0;
                if (c == '{') {
                    int close = SourceText.closing(body, i);
                    i = close < 0 ? body.length() : close;
                } else if (c == '=') {
                    i = valueEnd(body, i + 1, needsSemicolon);
                }
                start = i + 1;
            }
        }
        if (isEnum && fields.isEmpty()) {
            SourceText.split(body.replaceAll(";[\\s\\S]*", "")).stream().map(value -> value.replaceAll("[^\\w][\\s\\S]*", ""))
                .filter(value -> value.matches("[A-Za-z]\\w*")).forEach(value -> fields.add(new Member(value, null)));
        }
    }

    private static boolean isArrow(String body, int position) {
        return position + 1 < body.length() && body.charAt(position + 1) == '>';
    }

    /** Skips the value of a field, which can be a function. */
    private static int valueEnd(String body, int start, boolean needsSemicolon) {
        for (int i = start; i < body.length(); i++) {
            char c = body.charAt(i);
            if (c == '{' || c == '(' || c == '[') {
                int close = SourceText.closing(body, i);
                if (close < 0) {
                    return body.length();
                }
                i = close;
            } else if (c == ';' || c == '\n' && !needsSemicolon && !body.substring(start, i).isBlank()) {
                return i;
            }
        }
        return body.length();
    }

    private static void member(String text, String type, Style style, List<Member> fields, List<Member> methods) {
        String code = withoutAnnotations(text).strip();
        if (code.isEmpty() || STATEMENT.matcher(code).matches() || code.startsWith("}") || code.startsWith(")")) {
            return;
        }
        int open = code.indexOf('(');
        if (open < 0) {
            field(code, style).ifPresent(fields::add);
            return;
        }
        Matcher name = Pattern.compile("([A-Za-z_]\\w*)\\s*(?:<[^(]*>)?\\s*$").matcher(code.substring(0, open));
        int close = SourceText.closing(code, open);
        if (!name.find() || close < 0) {
            return;
        }
        List<String> parameters = SourceText.arguments(code, open);
        if (name.group(1).equals("constructor") || name.group(1).equals("__construct")) {
            parameters.stream().filter(parameter -> withoutAnnotations(parameter).strip().matches("(?s)(?:public|private|protected|readonly)\\b.*"))
                .forEach(parameter -> field(parameter, style).ifPresent(fields::add));
            return;
        }
        if (name.group(1).equals(type)) {
            return;
        }
        String before = MODIFIER.matcher(code.substring(0, name.start()).strip() + " ").replaceFirst("").strip();
        String after = code.substring(close + 1).strip();
        String result = after.startsWith(":") ? after.substring(1).strip() : style == Style.TYPE_FIRST ? before : "";
        String names = parameters.stream().map(parameter -> field(parameter, style).map(Member::name).orElse("")).filter(text2 -> !text2.isEmpty())
            .collect(Collectors.joining(", "));
        methods.add(new Member(name.group(1) + "(" + names + ")", shorten(result)));
    }

    private static java.util.Optional<Member> field(String text, Style style) {
        String code = MODIFIER.matcher(withoutAnnotations(text).strip().replaceAll("\\s*=(?!>)[\\s\\S]*", "")).replaceFirst("").strip();
        if (style == Style.TYPE_LAST) {
            Matcher matcher = Pattern.compile("^(?:\\.\\.\\.)?[#]?([A-Za-z_$][\\w$]*)\\s*[?!]?\\s*(?::\\s*([\\s\\S]+))?$").matcher(code);
            return matcher.matches() ? java.util.Optional.of(new Member(matcher.group(1), shorten(matcher.group(2)))) : java.util.Optional.empty();
        }
        Matcher matcher = Pattern.compile("^(?:([\\w\\\\.?|<>\\[\\], ]*[\\w>\\]?])\\s*[ &]\\s*)?[$&.]*([A-Za-z_]\\w*)$").matcher(code.replaceAll("\\s+", " "));
        return matcher.matches() && (matcher.group(1) != null || code.startsWith("$"))
            ? java.util.Optional.of(new Member(matcher.group(2), shorten(matcher.group(1)))) : java.util.Optional.empty();
    }

    /** Removes "@Name(...)" and "[Name(...)]" in front of a member. */
    private static String withoutAnnotations(String text) {
        String code = text.strip();
        while (true) {
            Matcher annotation = Pattern.compile("^@[\\w.:]+\\s*").matcher(code);
            int end;
            if (annotation.find()) {
                end = annotation.end();
                if (end < code.length() && code.charAt(end) == '(') {
                    end = SourceText.closing(code, end) + 1;
                }
            } else if (code.startsWith("[")) {
                end = SourceText.closing(code, 0) + 1;
            } else {
                return code;
            }
            if (end <= 0) {
                return "";
            }
            code = code.substring(end).strip();
        }
    }

    private static List<Draft> go(String path, String code) {
        Map<String, Draft> types = new java.util.LinkedHashMap<>();
        Matcher type = GO_TYPE.matcher(code);
        while (type.find()) {
            int close = SourceText.closing(code, type.end());
            String body = close < 0 ? "" : code.substring(type.end() + 1, close);
            Draft draft = new Draft(type.group(1), type.group(2), path, line(code, type.start()), new ArrayList<>(), new LinkedHashSet<>(), new ArrayList<>(), new ArrayList<>());
            addWords(draft.words(), body);
            body.lines().map(String::strip).forEach(line -> {
                Matcher field = Pattern.compile("^(\\w+)(?:\\s*,\\s*\\w+)*\\s+([^\\s`(][^`]*)").matcher(line);
                Matcher method = Pattern.compile("^(\\w+)\\(").matcher(line);
                if (method.find()) {
                    draft.methods().add(new Member(method.group(1) + "()", null));
                } else if (field.find()) {
                    draft.fields().add(new Member(field.group(1), shorten(field.group(2))));
                } else if (line.matches("\\*?(?:\\w+\\.)?[A-Z]\\w*")) {
                    draft.parents().add(line.replaceAll(".*[.*]", ""));
                }
            });
            types.put(type.group(1), draft);
        }
        Matcher method = GO_METHOD.matcher(code);
        while (method.find()) {
            Draft draft = types.get(method.group(1));
            if (draft != null) {
                draft.methods().add(new Member(method.group(2) + "()", null));
                int open = code.indexOf('{', method.end());
                int close = open < 0 ? -1 : SourceText.closing(code, open);
                if (close > 0) {
                    addWords(draft.words(), code.substring(method.end(), close));
                }
            }
        }
        return List.copyOf(types.values());
    }

    // ==================== Languages without brackets ====================

    private static List<Draft> python(String path, String source) {
        String code = source.replaceAll("(?m)(?<=^|\\s)#.*$", "");
        List<Draft> types = new ArrayList<>();
        Matcher type = PYTHON_TYPE.matcher(code);
        while (type.find()) {
            String body = indented(code, type.end(), type.group(1).length());
            Draft draft = new Draft(type.group(2), "class", path, line(code, type.start(2)),
                type.group(3) == null ? List.of() : Stream.of(type.group(3).split(",")).map(String::strip).filter(name -> !name.contains("="))
                    .map(name -> name.replaceAll("\\[.*", "").replaceAll(".*\\.", "")).filter(name -> name.matches("\\w+") && !name.equals("object")).toList(),
                new LinkedHashSet<>(), new ArrayList<>(), new ArrayList<>());
            addWords(draft.words(), body);
            Matcher method = PYTHON_METHOD.matcher(body);
            int indent = -1;
            int first = body.length();
            while (method.find()) {
                indent = indent < 0 ? method.group(1).length() : indent;
                if (method.group(1).length() == indent) {
                    first = Math.min(first, method.start());
                    int close = SourceText.closing(body, method.end() - 1);
                    String parameters = close < 0 ? "" : SourceText.arguments(body, method.end() - 1).stream().map(text -> text.replaceAll("[:=][\\s\\S]*", "").strip())
                        .filter(text -> !text.matches("self|cls|\\*|/")).collect(Collectors.joining(", "));
                    if (!method.group(2).equals("__init__")) {
                        draft.methods().add(new Member(method.group(2) + "(" + parameters + ")", null));
                    }
                }
            }
            Matcher field = PYTHON_FIELD.matcher(body.substring(0, first));
            while (field.find()) {
                if (field.group(3) != null || field.group(4) != null) {
                    draft.fields().add(new Member(field.group(2), shorten(field.group(3) != null ? field.group(3) : field.group(4))));
                }
            }
            Matcher self = PYTHON_SELF.matcher(body);
            while (self.find() && draft.fields().size() < MAX_MEMBERS) {
                String name = self.group(1);
                if (draft.fields().stream().noneMatch(known -> known.name().equals(name))) {
                    draft.fields().add(new Member(name, shorten(self.group(2) != null ? self.group(2) : self.group(3))));
                }
            }
            types.add(draft);
        }
        return types;
    }

    private static List<Draft> ruby(String path, String source) {
        String code = source.replaceAll("(?m)^\\s*#.*$", "");
        List<Draft> types = new ArrayList<>();
        Matcher type = RUBY_TYPE.matcher(code);
        while (type.find()) {
            Matcher end = Pattern.compile("^" + type.group(1) + "end\\b", Pattern.MULTILINE).matcher(code);
            String body = code.substring(type.end(), end.find(type.end()) ? end.start() : code.length());
            Draft draft = new Draft(type.group(2), "class", path, line(code, type.start(2)), type.group(3) == null ? List.of() : List.of(type.group(3)),
                new LinkedHashSet<>(), new ArrayList<>(), new ArrayList<>());
            addWords(draft.words(), body);
            Matcher field = RUBY_FIELD.matcher(body);
            while (field.find()) {
                for (String name : field.group(2).split("\\s*,\\s*")) {
                    draft.fields().add(new Member(name.substring(1), field.group(1).startsWith("attr") ? null : field.group(1)));
                }
            }
            Matcher method = RUBY_METHOD.matcher(body);
            while (method.find()) {
                draft.methods().add(new Member(method.group(1) + "()", null));
            }
            types.add(draft);
        }
        return types;
    }

    /** Returns the lines after a position that are further to the right. */
    private static String indented(String code, int start, int indent) {
        StringBuilder body = new StringBuilder();
        for (String line : code.substring(start).split("\n", -1)) {
            if (!line.isBlank() && !body.isEmpty() && line.length() - line.stripLeading().length() <= indent) {
                break;
            }
            body.append(line).append('\n');
        }
        return body.toString();
    }

    // ==================== Text ====================

    private static void addWords(Set<String> words, String text) {
        TYPE_NAME.matcher(text).results().map(match -> match.group()).forEach(words::add);
    }

    /** Replaces comments and the content of texts with spaces. */
    private static String plain(String source) {
        StringBuilder code = new StringBuilder(SourceText.withoutComments(source));
        int position = 0;
        while (position < code.length()) {
            char c = code.charAt(position);
            if (c != '"' && c != '\'' && c != '`') {
                position++;
                continue;
            }
            int end = Math.min(code.length(), Math.max(position + 1, SourceText.textEnd(source, position)));
            for (int i = position; i < end; i++) {
                if (code.charAt(i) != '\n') {
                    code.setCharAt(i, ' ');
                }
            }
            position = end;
        }
        return code.toString();
    }

    private static int skipGenerics(String code, int position) {
        int start = skipSpace(code, position);
        if (start >= code.length() || code.charAt(start) != '<') {
            return position;
        }
        int depth = 0;
        for (int i = start; i < code.length(); i++) {
            depth += code.charAt(i) == '<' ? 1 : code.charAt(i) == '>' ? -1 : 0;
            if (depth == 0) {
                return i + 1;
            }
        }
        return position;
    }

    private static int skipSpace(String code, int position) {
        int next = position;
        while (next < code.length() && Character.isWhitespace(code.charAt(next))) {
            next++;
        }
        return next;
    }

    private static int line(String code, int position) {
        return 1 + (int) code.substring(0, position).chars().filter(c -> c == '\n').count();
    }

    private static String shorten(String type) {
        if (type == null || type.isBlank()) {
            return null;
        }
        String text = type.strip().replaceAll("\\s+", " ").replaceAll("[,;]$", "");
        return text.length() > MAX_TYPE_LENGTH ? text.substring(0, MAX_TYPE_LENGTH) + "..." : text;
    }

    private static String readFile(Path file) {
        try {
            return Files.size(file) > MAX_FILE_SIZE ? "" : Files.readString(file);
        } catch (IOException e) {
            return ""; // Not UTF-8, so there is no code to read
        }
    }
}
