package com.docarchitect.core.scanner.impl.deployment;

import com.docarchitect.parser.HclLexer;
import com.docarchitect.parser.HclParser;
import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Reads a file in the language of Terraform and OpenTofu.
 *
 * <p>Nothing is calculated, so functions in the file, such as the ones that read other files, are never run.</p>
 */
final class HclFile {

    private static final Pattern HEREDOC = Pattern.compile("<<-?[ \\t]*(\\w+)[ \\t]*\\r?\\n(.*?)^[ \\t]*\\1\\b", Pattern.DOTALL | Pattern.MULTILINE);
    private static final Pattern PLACEHOLDER = Pattern.compile("\"heredoc-(\\d+)\"");
    private static final Pattern QUOTED = Pattern.compile("\"[^\"]*\"");
    private static final Pattern REFERENCE = Pattern.compile("(?<![\\w.-])[a-zA-Z_][\\w-]*(?:(?:\\[[^\\]]*])*\\.(?:[\\w-]+|\\*))+");
    private static final Pattern INDEX = Pattern.compile("\\[[^\\]]*]");
    private static final Pattern ESCAPE = Pattern.compile("\\\\(.)");

    /**
     * A block, such as a resource.
     *
     * @param type first word, such as "resource"
     * @param labels words after the type
     * @param attributes values by name
     * @param blocks blocks inside this one
     * @param line line of the first word
     */
    record Block(String type, List<String> labels, Map<String, Expression> attributes, List<Block> blocks, int line) {

        String label(int index) {
            return index < labels.size() ? labels.get(index) : "";
        }

        /** Finds the first value with this name, here or in a block or object inside this one. */
        Expression find(String name) {
            Expression own = attributes.get(name);
            return own != null ? own : Stream.concat(attributes.values().stream().map(value -> value.find(name)), blocks.stream().map(block -> block.find(name)))
                .filter(value -> value != null).findFirst().orElse(null);
        }
    }

    /**
     * A value that isn't calculated.
     *
     * @param text content of a string without its quotes, or the source of anything else
     * @param isString whether the whole value is a string, which can have "${...}" in it
     * @param references names of other things that it uses, such as "var.name"
     * @param entries values by name, if it is an object
     * @param items values, if it is a list
     */
    record Expression(String text, boolean isString, List<String> references, Map<String, Expression> entries, List<Expression> items) {

        /** Finds the first value with this name in objects and lists inside this value. */
        Expression find(String name) {
            Expression own = entries.get(name);
            return own != null ? own : Stream.concat(entries.values().stream(), items.stream()).map(value -> value.find(name))
                .filter(value -> value != null).findFirst().orElse(null);
        }
    }

    private final List<String> heredocs = new ArrayList<>();

    private HclFile() {
    }

    /**
     * Reads the blocks of a file.
     *
     * @param content text of the file
     * @return its blocks. Attributes outside of blocks are left out
     * @throws IllegalArgumentException if the file isn't valid
     */
    static List<Block> parse(String content) {
        HclFile file = new HclFile();
        HclLexer lexer = new HclLexer(CharStreams.fromString(file.replaceHeredocs(content)));
        HclParser parser = new HclParser(new CommonTokenStream(lexer));
        parser.removeErrorListeners();
        parser.addErrorListener(new BaseErrorListener() {
            @Override
            public void syntaxError(Recognizer<?, ?> recognizer, Object symbol, int line, int column, String message, RecognitionException e) {
                throw new IllegalArgumentException("line " + line + ": " + message);
            }
        });
        return file.blocks(parser.file().statement());
    }

    /** Lines stay where they are, so the line of a block is still right. */
    private String replaceHeredocs(String content) {
        return HEREDOC.matcher(content).replaceAll(match -> {
            heredocs.add(match.group(2));
            return Matcher.quoteReplacement("\"heredoc-" + (heredocs.size() - 1) + "\"" + "\n".repeat((int) match.group().lines().count() - 1));
        });
    }

    private List<Block> blocks(List<HclParser.StatementContext> statements) {
        return statements.stream().filter(statement -> statement.block() != null).map(statement -> {
            HclParser.BlockContext block = statement.block();
            Map<String, Expression> attributes = new LinkedHashMap<>();
            block.statement().stream().map(HclParser.StatementContext::attribute).filter(attribute -> attribute != null)
                .forEach(attribute -> attributes.put(attribute.ID().getText(), expression(new ArrayList<>(attribute.term()))));
            return new Block(block.ID().getText(), block.label().stream().map(label -> label.getText().replace("\"", "")).toList(),
                attributes, blocks(block.statement()), block.getStart().getLine());
        }).toList();
    }

    private Expression expression(List<ParseTree> terms) {
        StringBuilder text = new StringBuilder();
        terms.forEach(term -> append(text, term));
        String source = text.toString().strip();
        Map<String, Expression> entries = new LinkedHashMap<>();
        List<Expression> items = new ArrayList<>();
        // The arguments of a function can have objects too, as in jsonencode({...})
        terms.stream().map(term -> term instanceof HclParser.TermContext context ? context.brackets() : null).filter(brackets -> brackets != null)
            .forEach(brackets -> readBrackets(brackets, entries, items));
        boolean isString = terms.size() == 1 && source.startsWith("\"");
        return new Expression(isString ? content(source) : source, isString, references(source), entries, items);
    }

    private void readBrackets(HclParser.BracketsContext brackets, Map<String, Expression> entries, List<Expression> items) {
        boolean isObject = brackets.getChild(0).getText().equals("{");
        List<ParseTree> part = new ArrayList<>();
        for (int i = 1; i < brackets.getChildCount(); i++) {
            ParseTree child = brackets.getChild(i);
            boolean isLast = i == brackets.getChildCount() - 1;
            boolean isLineEnd = child instanceof TerminalNode node && node.getSymbol().getType() == HclParser.NL;
            if (!isLast && !child.getText().equals(",") && !isLineEnd) {
                part.add(child);
            } else if (!part.isEmpty() && (isLast || isObject || !isLineEnd)) {
                addPart(part, isObject, entries, items);
                part = new ArrayList<>();
            }
        }
    }

    private void addPart(List<ParseTree> part, boolean isObject, Map<String, Expression> entries, List<Expression> items) {
        boolean isEntry = isObject && part.size() > 2 && (part.get(1).getText().equals("=") || part.get(1).getText().equals(":"));
        if (isEntry) {
            entries.put(part.getFirst().getText().replace("\"", ""), expression(part.subList(2, part.size())));
        } else {
            items.add(expression(part));
        }
    }

    /** Puts spaces between words, and keeps the parts of a name together. */
    private static void append(StringBuilder text, ParseTree tree) {
        if (tree instanceof TerminalNode node) {
            String word = node.getText();
            boolean isJoined = word.equals(".") || word.equals("[") || word.equals("(") || word.equals("]") || word.equals(")")
                || text.isEmpty() || ".[(".indexOf(text.charAt(text.length() - 1)) >= 0;
            text.append(isJoined ? "" : " ").append(word.isBlank() ? "" : word);
            return;
        }
        for (int i = 0; i < tree.getChildCount(); i++) {
            append(text, tree.getChild(i));
        }
    }

    private String content(String string) {
        Matcher placeholder = PLACEHOLDER.matcher(string);
        return placeholder.matches() ? heredocs.get(Integer.parseInt(placeholder.group(1)))
            : ESCAPE.matcher(string.substring(1, string.length() - 1)).replaceAll("$1");
    }

    /** Finds names in the code of a value, and in the "${...}" of its strings. */
    private List<String> references(String source) {
        StringBuilder code = new StringBuilder();
        int start = 0;
        while (start < source.length()) {
            int quote = source.indexOf('"', start);
            code.append(source, start, quote < 0 ? source.length() : quote).append(' ');
            if (quote < 0) {
                break;
            }
            start = readString(source, quote + 1, code);
        }
        // Quotes in a heredoc are only text
        PLACEHOLDER.matcher(source).results().map(match -> heredocs.get(Integer.parseInt(match.group(1)))).forEach(text -> {
            for (int i = text.indexOf("${"); i >= 0; i = text.indexOf("${", i)) {
                i = readCode(text, i + 2, code);
            }
        });
        return REFERENCE.matcher(QUOTED.matcher(code).replaceAll(" ")).results()
            .map(match -> INDEX.matcher(match.group()).replaceAll("")).distinct().toList();
    }

    /** Adds the code inside a string, and returns where the string ends. */
    private static int readString(String text, int start, StringBuilder code) {
        int i = start;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '"') {
                return i + 1;
            } else if (c == '\\') {
                i += 2;
            } else if ((c == '$' || c == '%') && text.startsWith("{", i + 1)) {
                i = readCode(text, i + 2, code);
            } else {
                i++;
            }
        }
        return text.length();
    }

    private static int readCode(String text, int start, StringBuilder code) {
        int depth = 1;
        int i = start;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '"') {
                i = readString(text, i + 1, code.append(' '));
                continue;
            }
            depth += c == '{' ? 1 : c == '}' ? -1 : 0;
            i++;
            if (depth == 0) {
                break;
            }
            code.append(c);
        }
        code.append(' ');
        return i;
    }
}
