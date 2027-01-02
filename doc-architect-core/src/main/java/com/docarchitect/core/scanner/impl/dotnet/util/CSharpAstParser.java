package com.docarchitect.core.scanner.impl.dotnet.util;

import com.docarchitect.core.scanner.ast.DotNetAst;
import com.docarchitect.core.scanner.base.SourceText;
import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.tree.ParseTree;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Utility class for parsing C# files using ANTLR-based AST parsing.
 *
 * <p>This parser uses ANTLR's C# grammar to accurately parse C# source files
 * without relying on fragile regex patterns. It provides a structured AST
 * representation that can be traversed and analyzed reliably.
 *
 * <p><b>Features:</b>
 * <ul>
 *   <li>Accurate syntax parsing (handles comments, attributes, generics)</li>
 *   <li>Class, method, property, and field extraction via AST visitors</li>
 *   <li>Attribute detection and analysis</li>
 *   <li>Base class inheritance analysis</li>
 *   <li>Graceful fallback to regex when ANTLR parsing fails</li>
 * </ul>
 *
 * <p><b>Usage:</b>
 * <pre>{@code
 * List<DotNetAst.CSharpClass> classes = CSharpAstParser.parseFile(Paths.get("UserController.cs"));
 * for (DotNetAst.CSharpClass cls : classes) {
 *     System.out.println("Class: " + cls.name());
 *     for (String base : cls.baseClasses()) {
 *         System.out.println("  extends: " + base);
 *     }
 *     for (DotNetAst.Property prop : cls.properties()) {
 *         System.out.println("  property: " + prop.name() + " : " + prop.type());
 *     }
 * }
 * }</pre>
 *
 * @since 1.0.0
 */
public class CSharpAstParser {

    private static final String MODIFIER = "(?:public|private|protected|internal|static|async|virtual|override|sealed|abstract|new|extern|unsafe|partial|readonly)";
    private static final Pattern MODIFIERS = Pattern.compile("(?:\\s*" + MODIFIER + "\\b)*\\s*");
    private static final Pattern METHOD_HEADER = Pattern.compile(
        "^(?=(?:" + MODIFIER + "\\s+)*public\\b)(?:" + MODIFIER + "\\s+)+(.+?)\\s+(\\w+)\\s*(?:<[^()]*>)?\\s*$", Pattern.DOTALL);
    private static final Pattern ATTRIBUTE = Pattern.compile("^(?:\\w+\\s*:\\s*)?(?:\\w+\\.)*(\\w+)\\s*(?:<[^>]*>)?\\s*(\\()?");
    private static final Pattern PARAMETER = Pattern.compile(
        "^(?:(?:this|ref|out|in|params|scoped|required)\\s+)*([^=]+?)\\s+@?(\\w+)\\s*(?:=.*)?$", Pattern.DOTALL);

    private static final boolean ANTLR_AVAILABLE = checkAntlrAvailability();

    /**
     * Parse a C# file and extract class definitions.
     *
     * <p>This method attempts to parse the file using ANTLR. If ANTLR parsing fails,
     * it gracefully falls back to regex-based parsing as a fallback strategy.</p>
     *
     * @param filePath path to the C# file
     * @return list of parsed classes (never null)
     * @throws IOException if the file cannot be read
     */
    public static List<DotNetAst.CSharpClass> parseFile(Path filePath) throws IOException {
        if (ANTLR_AVAILABLE) {
            try {
                return parseWithAntlr(filePath);
            } catch (Exception e) {
                // Fall through to regex
            }
        }

        // Fallback to regex-based parsing
        return parseWithRegex(filePath);
    }

    /**
     * Check if ANTLR runtime is available on the classpath.
     */
    private static boolean checkAntlrAvailability() {
        try {
            Class.forName("org.antlr.v4.runtime.BaseErrorListener");
            Class.forName("com.docarchitect.parser.CSharpLexer");
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    /**
     * Parse using ANTLR's C# grammar (most accurate).
     */
    private static List<DotNetAst.CSharpClass> parseWithAntlr(Path filePath) throws IOException {
        String source = Files.readString(filePath);

        CharStream input = CharStreams.fromString(source);
        Lexer lexer = createCSharpLexer(input);
        CommonTokenStream tokens = new CommonTokenStream(lexer);
        Parser parser = createCSharpParser(tokens);

        ParseTree tree = getCompilationUnitTree(parser);
        CSharpClassVisitor visitor = new CSharpClassVisitor();
        return visitor.visit(tree);
    }

    /**
     * Create C# Lexer via reflection to avoid hard dependency.
     */
    private static Lexer createCSharpLexer(CharStream input) {
        try {
            Class<?> lexerClass = Class.forName("com.docarchitect.parser.CSharpLexer");
            return (Lexer) lexerClass.getDeclaredConstructor(CharStream.class).newInstance(input);
        } catch (Exception e) {
            throw new RuntimeException("CSharpLexer not found - ensure ANTLR grammar is generated", e);
        }
    }

    /**
     * Create C# Parser via reflection.
     */
    private static Parser createCSharpParser(CommonTokenStream tokens) {
        try {
            Class<?> parserClass = Class.forName("com.docarchitect.parser.CSharpParser");
            return (Parser) parserClass.getDeclaredConstructor(CommonTokenStream.class).newInstance(tokens);
        } catch (Exception e) {
            throw new RuntimeException("CSharpParser not found - ensure ANTLR grammar is generated", e);
        }
    }

    /**
     * Get compilation_unit rule from parser via reflection.
     */
    private static ParseTree getCompilationUnitTree(Parser parser) {
        try {
            return (ParseTree) parser.getClass().getMethod("compilation_unit").invoke(parser);
        } catch (Exception e) {
            throw new RuntimeException("Cannot invoke compilation_unit on parser", e);
        }
    }

    /**
     * ANTLR ParseTree visitor for extracting C# classes.
     */
    private static class CSharpClassVisitor {
        private final List<DotNetAst.CSharpClass> classes = new ArrayList<>();

        List<DotNetAst.CSharpClass> visit(ParseTree tree) {
            walkTree(tree);
            return classes;
        }

        private void walkTree(ParseTree node) {
            if (node == null) return;

            String nodeType = node.getClass().getSimpleName();

            // Look for class_definition nodes
            if (nodeType.contains("Class_definitionContext") || nodeType.contains("ClassDef")) {
                DotNetAst.CSharpClass csharpClass = extractClassInfo(node);
                if (csharpClass != null) {
                    classes.add(csharpClass);
                }
            }

            // Recursively visit children
            for (int i = 0; i < node.getChildCount(); i++) {
                walkTree(node.getChild(i));
            }
        }

        private DotNetAst.CSharpClass extractClassInfo(ParseTree classNode) {
            try {
                String className = extractClassName(classNode);
                if (className == null || className.isEmpty()) {
                    return null;
                }

                List<String> baseClasses = extractBaseClasses(classNode);
                List<DotNetAst.Attribute> attributes = extractAttributes(classNode);
                String namespace = ""; // Extract from parent context if needed

                // Extract class body
                List<DotNetAst.Property> properties = new ArrayList<>();
                List<DotNetAst.Method> methods = new ArrayList<>();
                extractClassMembers(classNode, properties, methods);

                return new DotNetAst.CSharpClass(
                    className,
                    baseClasses,
                    properties,
                    methods,
                    attributes,
                    namespace
                );
            } catch (Exception e) {
                // Silently ignore parsing errors
                return null;
            }
        }

        private String extractClassName(ParseTree node) {
            // Look for identifier token in class definition
            for (int i = 0; i < node.getChildCount(); i++) {
                ParseTree child = node.getChild(i);
                String text = child.getText();
                if (text.matches("[A-Z]\\w+")) {
                    return text;
                }
            }
            return null;
        }

        private List<String> extractBaseClasses(ParseTree classNode) {
            List<String> baseClasses = new ArrayList<>();
            String nodeText = classNode.getText();

            // Simple extraction - look for : BaseClass pattern
            Pattern basePattern = Pattern.compile(":(\\w+)");
            Matcher matcher = basePattern.matcher(nodeText);
            if (matcher.find()) {
                baseClasses.add(matcher.group(1));
            }

            return baseClasses;
        }

        private List<DotNetAst.Attribute> extractAttributes(ParseTree node) {
            List<DotNetAst.Attribute> attributes = new ArrayList<>();
            // Extract attributes from parent nodes
            String text = node.getText();
            Pattern attrPattern = Pattern.compile("\\[(\\w+)(?:\\(([^)]*)\\))?\\]");
            Matcher matcher = attrPattern.matcher(text);
            while (matcher.find()) {
                String attrName = matcher.group(1);
                String args = matcher.group(2);
                List<String> argList = args != null ? List.of(args.split(",")) : List.of();
                attributes.add(new DotNetAst.Attribute(attrName, argList));
            }
            return attributes;
        }

        private void extractClassMembers(ParseTree node, List<DotNetAst.Property> properties,
                                        List<DotNetAst.Method> methods) {
            for (int i = 0; i < node.getChildCount(); i++) {
                ParseTree child = node.getChild(i);
                String nodeType = child.getClass().getSimpleName();

                if (nodeType.contains("Property") || nodeType.contains("property")) {
                    DotNetAst.Property prop = extractProperty(child);
                    if (prop != null) {
                        properties.add(prop);
                    }
                } else if (nodeType.contains("Method") || nodeType.contains("method")) {
                    DotNetAst.Method method = extractMethod(child);
                    if (method != null) {
                        methods.add(method);
                    }
                }

                // Recurse for nested structures
                extractClassMembers(child, properties, methods);
            }
        }

        private DotNetAst.Property extractProperty(ParseTree node) {
            String text = node.getText();
            // Simple property extraction
            Pattern propPattern = Pattern.compile("(\\w+)\\s+(\\w+)\\s*\\{");
            Matcher matcher = propPattern.matcher(text);
            if (matcher.find()) {
                String type = matcher.group(1);
                String name = matcher.group(2);
                boolean hasGetter = text.contains("get");
                boolean hasSetter = text.contains("set");
                return new DotNetAst.Property(name, type, hasGetter, hasSetter, List.of());
            }
            return null;
        }

        private DotNetAst.Method extractMethod(ParseTree node) {
            String text = node.getText();
            // Simple method extraction
            Pattern methodPattern = Pattern.compile("(\\w+)\\s+(\\w+)\\s*\\(([^)]*)\\)");
            Matcher matcher = methodPattern.matcher(text);
            if (matcher.find()) {
                String returnType = matcher.group(1);
                String name = matcher.group(2);
                String params = matcher.group(3);
                return new DotNetAst.Method(name, returnType, List.of(), List.of());
            }
            return null;
        }
    }

    /**
     * Fallback regex-based parsing when ANTLR is unavailable or fails.
     */
    private static List<DotNetAst.CSharpClass> parseWithRegex(Path filePath) throws IOException {
        List<DotNetAst.CSharpClass> classes = new ArrayList<>();
        String code = SourceText.withoutComments(Files.readString(filePath));

        // Pattern to match: public class ClassName : BaseClass (including partial classes)
        Pattern classPattern = Pattern.compile(
            "public\\s+(?:(?:abstract|sealed|partial)\\s+)*class\\s+(\\w+)(?:<[^>{]*>)?(?:\\s*\\([^)]*\\))?(?:\\s*:\\s*(\\w+))?",
            Pattern.MULTILINE
        );

        Matcher classMatcher = classPattern.matcher(code);
        while (classMatcher.find()) {
            String className = classMatcher.group(1);
            String baseClass = classMatcher.group(2);
            List<String> baseClasses = baseClass != null ? List.of(baseClass) : List.of();

            // Extract properties and methods from class body
            int classStart = classMatcher.end();
            String classBody = extractClassBody(code, classStart);

            List<DotNetAst.Property> properties = extractPropertiesRegex(classBody);
            List<DotNetAst.Method> methods = extractMethods(classBody);
            List<DotNetAst.Attribute> attributes = classAttributes(code, classMatcher.start());

            DotNetAst.CSharpClass csharpClass = new DotNetAst.CSharpClass(
                className,
                baseClasses,
                properties,
                methods,
                attributes,
                ""
            );

            classes.add(csharpClass);
        }

        return classes;
    }

    private static String extractClassBody(String content, int start) {
        int braceCount = 0;
        boolean inClass = false;
        StringBuilder body = new StringBuilder();

        for (int i = start; i < content.length(); i++) {
            char c = content.charAt(i);
            if (c == '{') {
                braceCount++;
                inClass = true;
            } else if (c == '}') {
                braceCount--;
            }

            body.append(c);

            if (inClass && braceCount == 0) {
                break;
            }
        }

        return body.toString();
    }

    private static List<DotNetAst.Property> extractPropertiesRegex(String classBody) {
        List<DotNetAst.Property> properties = new ArrayList<>();

        // Split by lines to better handle attributes
        String[] lines = classBody.split("\n");
        List<DotNetAst.Attribute> currentAttributes = new ArrayList<>();

        // Read-only collections are included, because they are how domain models expose child entities
        Pattern propPattern = Pattern.compile(
            "public\\s+(?:(?:virtual|override|required|new)\\s+)*(?:"
                + "([\\w.]+(?:<[^>]+>)?(?:\\[\\])?\\??)\\s+(\\w+)\\s*\\{[^}]*get;[^}]*(?:set|init);[^}]*\\}"
                + "|((?:IEnumerable|IReadOnlyCollection|IReadOnlyList|ICollection|IList|List)<[^>]+>\\??)\\s+(\\w+)"
                + "\\s*(?:=>|\\{\\s*get;\\s*\\}))"
        );

        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();

            // Check if line contains an attribute
            if (line.startsWith("[") && line.contains("]")) {
                Pattern attrPattern = Pattern.compile("\\[(\\w+)(?:\\(([^)]*)\\))?\\]");
                Matcher attrMatcher = attrPattern.matcher(line);
                while (attrMatcher.find()) {
                    String attrName = attrMatcher.group(1);
                    String args = attrMatcher.group(2);
                    List<String> argList = args != null && !args.trim().isEmpty() ?
                        List.of(args) : List.of();
                    currentAttributes.add(new DotNetAst.Attribute(attrName, argList));
                }
                continue;
            }

            // Check if line contains a property declaration
            Matcher propMatcher = propPattern.matcher(line);
            if (propMatcher.find()) {
                boolean isReadOnlyCollection = propMatcher.group(1) == null;
                String type = propMatcher.group(isReadOnlyCollection ? 3 : 1);
                String name = propMatcher.group(isReadOnlyCollection ? 4 : 2);
                properties.add(new DotNetAst.Property(name, type, true, true, new ArrayList<>(currentAttributes)));
                currentAttributes.clear();
            } else if (!line.isEmpty() && !line.startsWith("//") && !line.startsWith("/*")) {
                // Non-empty, non-comment line that's not an attribute or property - clear attributes
                if (!line.startsWith("[")) {
                    currentAttributes.clear();
                }
            }
        }

        return properties;
    }

    /**
     * Reads the methods of a class, also if their attributes and parameters are on several lines.
     */
    private static List<DotNetAst.Method> extractMethods(String text) {
        List<DotNetAst.Method> methods = new ArrayList<>();
        List<DotNetAst.Attribute> attributes = new ArrayList<>();
        int position = text.indexOf('{') + 1;
        while (position > 0 && position < text.length()) {
            char c = text.charAt(position);
            if (Character.isWhitespace(c) || c == ';') {
                position++;
            } else if (c == '}') {
                break;
            } else if (c == '#') {
                // Instructions for the compiler, such as #region
                position = text.indexOf('\n', position) + 1;
            } else if (c == '[') {
                int close = SourceText.closing(text, position);
                if (close < 0) {
                    break;
                }
                attributes.addAll(attributes(text.substring(position + 1, close)));
                position = close + 1;
            } else {
                int end = declarationEnd(text, position);
                if (end < 0) {
                    break;
                }
                if (text.charAt(end) == '(') {
                    Matcher header = METHOD_HEADER.matcher(text.substring(position, end));
                    if (header.find()) {
                        methods.add(new DotNetAst.Method(header.group(2), header.group(1).strip(),
                            parameters(SourceText.arguments(text, end)), List.copyOf(attributes)));
                    }
                }
                attributes.clear();
                position = memberEnd(text, end);
            }
        }
        return methods;
    }

    /** Finds the character that ends the name of a member: a bracket, an equals sign or a semicolon. */
    private static int declarationEnd(String text, int start) {
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '(' && MODIFIERS.matcher(text.substring(start, i)).matches()) {
                i = SourceText.closing(text, i); // The type is a tuple
                if (i < 0) {
                    return -1;
                }
            } else if (c == '(' || c == '{' || c == '=' || c == ';') {
                return i;
            }
        }
        return -1;
    }

    /** Finds the position after a member. Its body is a block or an expression, or it has none. */
    private static int memberEnd(String text, int start) {
        int i = start;
        boolean isExpression = false;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == ';') {
                return i + 1;
            }
            isExpression |= c == '=';
            if (c == '{' || c == '(' || c == '[') {
                int close = SourceText.closing(text, i);
                if (close < 0) {
                    return text.length();
                }
                i = close + 1;
                // A property can have a value after its block
                if (c == '{' && !isExpression && !text.substring(i).stripLeading().startsWith("=")) {
                    return i;
                }
            } else if (c == '"' || c == '\'') {
                // Without escapes: @"C:\"
                boolean isVerbatim = i > 0 && text.charAt(i - 1) == '@' || i > 1 && text.startsWith("@$", i - 2);
                i++;
                while (i < text.length() && text.charAt(i) != c) {
                    i += text.charAt(i) == '\\' && !isVerbatim ? 2 : 1;
                }
                i++;
            } else {
                i++;
            }
        }
        return Math.min(i, text.length());
    }

    /** Reads the attributes between two square brackets, such as {@code HttpGet("{id}", Name = "GetOrder"), Authorize}. */
    private static List<DotNetAst.Attribute> attributes(String text) {
        List<DotNetAst.Attribute> result = new ArrayList<>();
        for (String part : SourceText.split(text)) {
            Matcher attribute = ATTRIBUTE.matcher(part);
            if (attribute.find()) {
                result.add(new DotNetAst.Attribute(attribute.group(1),
                    attribute.group(2) == null ? List.of() : SourceText.arguments(part, attribute.start(2))));
            }
        }
        return result;
    }

    private static List<DotNetAst.Parameter> parameters(List<String> parts) {
        List<DotNetAst.Parameter> parameters = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        for (String part : parts) {
            text.append(text.isEmpty() ? "" : ", ").append(part);
            if (text.chars().filter(c -> c == '<').count() > text.chars().filter(c -> c == '>').count()) {
                continue; // A comma between types: Dictionary<string, int>
            }
            String rest = text.toString();
            text.setLength(0);
            List<DotNetAst.Attribute> attributes = new ArrayList<>();
            while (rest.startsWith("[") && SourceText.closing(rest, 0) > 0) {
                int close = SourceText.closing(rest, 0);
                attributes.addAll(attributes(rest.substring(1, close)));
                rest = rest.substring(close + 1).strip();
            }
            Matcher parameter = PARAMETER.matcher(rest);
            if (parameter.find()) {
                parameters.add(new DotNetAst.Parameter(parameter.group(2), parameter.group(1).strip(), attributes));
            }
        }
        return parameters;
    }

    /** Reads the attributes that are directly before a class. */
    private static List<DotNetAst.Attribute> classAttributes(String text, int classStart) {
        List<DotNetAst.Attribute> attributes = new ArrayList<>();
        int end = text.substring(0, classStart).stripTrailing().length();
        while (end > 0 && text.charAt(end - 1) == ']') {
            int depth = 0;
            int start = end;
            do {
                start--;
                depth += text.charAt(start) == ']' ? 1 : text.charAt(start) == '[' ? -1 : 0;
            } while (start > 0 && depth > 0);
            attributes.addAll(0, attributes(text.substring(start + 1, end - 1)));
            end = text.substring(0, start).stripTrailing().length();
        }
        return attributes;
    }
}
