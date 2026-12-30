package com.docarchitect.core.scanner.impl.python;

import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.scanner.base.AbstractApiSchemaScanner;
import com.docarchitect.core.util.Technologies;
import com.docarchitect.core.util.TypeExpression;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the fields of Pydantic models, SQLModel classes, dataclasses and enums that REST endpoints use.
 *
 * <p>A field with a default value, or that allows {@code None}, is optional.</p>
 */
public class PythonApiSchemaScanner extends AbstractApiSchemaScanner {

    private static final Pattern DECLARATION = Pattern.compile("^[ \\t]*class\\s+(\\w+)", Pattern.MULTILINE);
    private static final Pattern MULTILINE_STRING = Pattern.compile("\"\"\".*?\"\"\"|'''.*?'''", Pattern.DOTALL);
    private static final Pattern COMMENT = Pattern.compile("(?m)#[^'\"\\n]*$");
    private static final Pattern CLASS = Pattern.compile("^([ \\t]*)class\\s+(\\w+)\\s*(?:\\(([^)]*)\\))?\\s*:");
    private static final Pattern FIELD = Pattern.compile("(?s)^([a-zA-Z]\\w*)\\s*:\\s*(.+)$");
    private static final Pattern VALUE = Pattern.compile("(?s)^([A-Za-z]\\w*)\\s*=\\s*(.+)$");
    private static final Pattern FIELD_FUNCTION = Pattern.compile("(?s)^(?:\\w+\\.)?(?:Field|field|Body)\\s*\\((.*)\\)$");
    private static final Pattern ALIAS = Pattern.compile("\\b(?:serialization_)?alias\\s*=\\s*['\"]([^'\"]+)['\"]");

    @Override
    public String getId() {
        return "python-api-schemas";
    }

    @Override
    public String getDisplayName() {
        return "Python API Schema Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.PYTHON);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of("**/*.py");
    }

    @Override
    protected Pattern declarationPattern() {
        return DECLARATION;
    }

    @Override
    protected List<DeclaredType> parse(String content) {
        List<String> statements = statements(
            COMMENT.matcher(MULTILINE_STRING.matcher(content).replaceAll("\"\"")).replaceAll(""));
        List<DeclaredType> types = new ArrayList<>();
        for (int index = 0; index < statements.size(); index++) {
            Matcher header = CLASS.matcher(statements.get(index));
            if (header.find()) {
                types.add(readClass(header, statements.subList(index + 1, statements.size())));
            }
        }
        return types;
    }

    /** Joins lines until their brackets are closed, so a definition over several lines is one statement. */
    private static List<String> statements(String code) {
        List<String> statements = new ArrayList<>();
        StringBuilder statement = new StringBuilder();
        int depth = 0;
        for (String line : code.lines().toList()) {
            if (line.isBlank()) {
                continue;
            }
            statement.append(statement.isEmpty() ? "" : " ").append(statement.isEmpty() ? line.stripTrailing() : line.strip());
            for (char character : line.toCharArray()) {
                depth += "([{".indexOf(character) >= 0 ? 1 : ")]}".indexOf(character) >= 0 ? -1 : 0;
            }
            if (depth <= 0) {
                statements.add(statement.toString());
                statement.setLength(0);
                depth = 0;
            }
        }
        return statements;
    }

    private static DeclaredType readClass(Matcher header, List<String> following) {
        List<String> superTypes = header.group(3) == null ? List.of() : TypeExpression.split(header.group(3), ',').stream()
            .filter(superType -> !superType.contains("=")).map(superType -> TypeExpression.parse(superType).name()).toList();
        boolean isEnum = superTypes.stream().anyMatch(superType -> superType.endsWith("Enum"));
        List<DataEntity.Field> fields = new ArrayList<>();
        List<String> values = new ArrayList<>();
        int bodyIndent = following.isEmpty() ? 0 : indent(following.getFirst());
        for (String statement : following) {
            if (indent(statement) <= header.group(1).length()) {
                break;
            }
            if (indent(statement) != bodyIndent) {
                continue;
            }
            Matcher value = VALUE.matcher(statement.strip());
            Matcher field = FIELD.matcher(statement.strip());
            if (isEnum && value.matches()) {
                values.add(value.group(2).replaceAll("^['\"]|['\"]$", ""));
            } else if (!isEnum && field.matches()) {
                addField(fields, field.group(1), field.group(2));
            }
        }
        return new DeclaredType(header.group(2), superTypes, fields, values);
    }

    private static int indent(String line) {
        return line.length() - line.stripLeading().length();
    }

    private static void addField(List<DataEntity.Field> fields, String name, String definition) {
        List<String> parts = TypeExpression.split(definition, '=');
        String type = parts.getFirst();
        String defaultValue = parts.size() > 1 ? definition.substring(definition.indexOf('=', type.length()) + 1).strip() : null;
        if (type.contains("ClassVar") || name.equals("model_config") || name.equals("class")
            || defaultValue != null && defaultValue.matches("(?s)(?:\\w+\\.)?(?:Relationship|relationship|PrivateAttr)\\s*\\(.*")) {
            return;
        }
        TypeExpression parsed = TypeExpression.parse(type);
        Matcher alias = ALIAS.matcher(definition);
        fields.add(new DataEntity.Field(alias.find() ? alias.group(1) : name, type,
            parsed.nullable() || hasDefault(defaultValue), null));
    }

    private static boolean hasDefault(String value) {
        if (value == null || value.equals("...")) {
            return false;
        }
        Matcher function = FIELD_FUNCTION.matcher(value);
        if (!function.matches()) {
            return true;
        }
        List<String> arguments = TypeExpression.split(function.group(1), ',');
        boolean hasPositionalDefault = !arguments.isEmpty() && !arguments.getFirst().equals("...")
            && !arguments.getFirst().matches("(?s)\\w+\\s*=.*");
        return hasPositionalDefault || arguments.stream().anyMatch(argument -> argument.matches("(?s)default(?:_factory)?\\s*=.*"));
    }
}
