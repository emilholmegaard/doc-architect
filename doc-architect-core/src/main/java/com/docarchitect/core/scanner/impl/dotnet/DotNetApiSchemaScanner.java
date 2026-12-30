package com.docarchitect.core.scanner.impl.dotnet;

import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.scanner.base.AbstractApiSchemaScanner;
import com.docarchitect.core.util.Technologies;
import com.docarchitect.core.util.TypeExpression;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the public properties of C# classes, records and enums that REST endpoints use.
 *
 * <p>Property names are changed to camel case, as ASP.NET Core does, unless {@code [JsonPropertyName]} sets the name.
 * Properties of a nullable type, such as {@code string?}, are optional.</p>
 */
public class DotNetApiSchemaScanner extends AbstractApiSchemaScanner {

    private static final Pattern COMMENTS = Pattern.compile("/\\*.*?\\*/|(?<!:)//[^\\r\\n]*", Pattern.DOTALL);
    private static final Pattern DECLARATION = Pattern.compile(
        "\\b(?:class|struct|enum|record(?:\\s+(?:class|struct))?)\\s+([A-Z]\\w*)");
    private static final Pattern HEADER = Pattern.compile("\\b(class|struct|enum|record)(?:\\s+(?:class|struct))?\\s+([A-Z]\\w*)"
        + "(?:<[^>{(]*>)?\\s*(?:\\(((?:[^()]|\\([^()]*\\))*)\\))?\\s*(?::\\s*([^{;]+))?\\s*([{;])");
    private static final String ATTRIBUTES = "((?:\\[[^\\]]*\\]\\s*)*)";
    private static final String TYPE = "([\\w.]+(?:<[^;{}()=]*>)?(?:\\[\\])?\\??)";
    private static final Pattern PROPERTY = Pattern.compile(ATTRIBUTES
        + "public\\s+(?:(?:virtual|override|required|new|sealed)\\s+)*" + TYPE + "\\s+(\\w+)\\s*(?:\\{\\s*get\\b|=>)");
    private static final Pattern PARAMETER = Pattern.compile(ATTRIBUTES + TYPE + "\\s+(\\w+)");
    private static final Pattern JSON_NAME = Pattern.compile("JsonPropertyName\\s*\\(\\s*\"([^\"]+)\"");

    @Override
    public String getId() {
        return "dotnet-api-schemas";
    }

    @Override
    public String getDisplayName() {
        return ".NET API Schema Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.CSHARP, Technologies.DOTNET);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of("**/*.cs");
    }

    @Override
    protected Pattern declarationPattern() {
        return DECLARATION;
    }

    @Override
    protected List<DeclaredType> parse(String content) {
        List<DeclaredType> types = new ArrayList<>();
        readTypes(COMMENTS.matcher(content).replaceAll(" "), types);
        return types;
    }

    /** Reads the types in the code and returns the code without them. */
    private static String readTypes(String code, List<DeclaredType> types) {
        StringBuilder rest = new StringBuilder();
        Matcher header = HEADER.matcher(code);
        int position = 0;
        while (header.find(position)) {
            rest.append(code, position, header.start());
            int end = header.group(5).equals(";") ? header.end() : endOfBlock(code, header.end());
            String body = code.substring(header.end(), Math.max(header.end(), end - 1));
            types.add(readType(header, body, types));
            position = end;
        }
        return rest.append(code.substring(position)).toString();
    }

    private static DeclaredType readType(Matcher header, String body, List<DeclaredType> types) {
        List<DataEntity.Field> fields = new ArrayList<>();
        List<String> values = new ArrayList<>();
        if (header.group(1).equals("enum")) {
            TypeExpression.split(body, ',').forEach(value ->
                values.add(value.replaceFirst("(?s)^(?:\\[[^\\]]*\\]\\s*)*", "").replaceFirst("(?s)\\s*=.*", "")));
            return new DeclaredType(header.group(2), List.of(), fields, values);
        }
        if (header.group(3) != null && header.group(1).equals("record")) {
            TypeExpression.split(header.group(3), ',').forEach(parameter -> addField(fields, PARAMETER.matcher(parameter)));
        }
        Matcher properties = PROPERTY.matcher(readTypes(body, types));
        while (properties.find()) {
            addField(fields, properties.group(1), properties.group(2), properties.group(3));
        }
        List<String> superTypes = header.group(4) == null ? List.of() : TypeExpression.split(header.group(4), ',').stream()
            .map(type -> TypeExpression.parse(type.replaceFirst("(?s)\\(.*", "")).name()).toList();
        return new DeclaredType(header.group(2), superTypes, fields, values);
    }

    private static void addField(List<DataEntity.Field> fields, Matcher parameter) {
        if (parameter.find()) {
            addField(fields, parameter.group(1), parameter.group(2), parameter.group(3));
        }
    }

    private static void addField(List<DataEntity.Field> fields, String attributes, String type, String name) {
        if (attributes.contains("JsonIgnore")) {
            return;
        }
        Matcher jsonName = JSON_NAME.matcher(attributes);
        boolean isNullable = type.endsWith("?");
        fields.add(new DataEntity.Field(jsonName.find() ? jsonName.group(1) : camelCase(name),
            isNullable ? type.substring(0, type.length() - 1) : type, isNullable, null));
    }

    private static String camelCase(String name) {
        Matcher capitals = Pattern.compile("^\\p{Lu}+(?!\\p{Ll})|^\\p{Lu}").matcher(name);
        return capitals.find() ? capitals.group().toLowerCase(Locale.ROOT) + name.substring(capitals.end()) : name;
    }

    private static int endOfBlock(String code, int start) {
        int depth = 1;
        for (int index = start; index < code.length(); index++) {
            char character = code.charAt(index);
            depth += character == '{' ? 1 : character == '}' ? -1 : 0;
            if (depth == 0) {
                return index + 1;
            }
        }
        return code.length();
    }
}
