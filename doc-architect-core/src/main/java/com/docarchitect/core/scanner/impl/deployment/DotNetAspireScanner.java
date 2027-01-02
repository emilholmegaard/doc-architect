package com.docarchitect.core.scanner.impl.deployment;

import com.docarchitect.core.model.Component;
import com.docarchitect.core.model.ComponentType;
import com.docarchitect.core.model.Deployment;
import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.model.RelationshipType;
import com.docarchitect.core.scanner.DeploymentFacts;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.base.AbstractPackageDependencyScanner;
import com.docarchitect.core.scanner.base.AbstractScanner;
import com.docarchitect.core.util.Technologies;
import com.docarchitect.core.util.Technology;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the services, databases and references that a .NET Aspire host declares.
 *
 * <p>Understands hosts that add their resources one after another, which is how the templates do it:</p>
 * <pre>{@code
 * var db = builder.AddPostgres("postgres").AddDatabase("ordersdb");
 * builder.AddProject<Projects.Orders_Api>("orders-api").WithReference(db);
 * }</pre>
 */
public class DotNetAspireScanner extends AbstractScanner {

    private static final String PATTERN = "**/*.cs";
    private static final Pattern BUILDER = Pattern.compile("DistributedApplication\\s*\\.\\s*CreateBuilder");
    private static final Pattern COMMENT = Pattern.compile("(?<!:)//[^\n]*|/\\*[\\s\\S]*?\\*/");
    private static final Pattern VARIABLE = Pattern.compile("^\\s*(?:\\w+(?:<[^=]*>)?\\s+)?(\\w+)\\s*=(?![=>])");
    private static final Pattern RECEIVER = Pattern.compile("^[\\s{}]*(?:[^=(]*=)?\\s*(\\w+)\\s*\\.");
    private static final Pattern ADD = Pattern.compile("\\.\\s*Add(\\w+?)\\s*(?:<\\s*([\\w.:]+)\\s*>)?\\s*\\(\\s*(?:name:\\s*)?\"([^\"]+)\"(?:\\s*,\\s*@?\"([^\"]+)\")?");
    private static final Pattern REFERENCE = Pattern.compile("\\.\\s*WithReference\\s*\\(\\s*(\\w+)");
    private static final Pattern SETTING = Pattern.compile("\\.\\s*WithEnvironment\\s*\\(\\s*\"[^\"]*\"\\s*,\\s*(\\w+)\\s*\\)");
    private static final Pattern ENDPOINT = Pattern.compile("=\\s*(\\w+)\\s*\\.\\s*GetEndpoint\\s*\\(");
    private static final Pattern WORD = Pattern.compile("\\b[a-zA-Z_]\\w*\\b");
    /** Methods that add something with code from the same repository. */
    private static final Pattern CODE = Pattern.compile("\\w*Project|\\w*App|Dockerfile|Executable|Uvicorn\\w*|Golang\\w*");
    private static final Pattern PROXY = Pattern.compile("Yarp|ApiGateway");

    @Override
    public String getId() {
        return "dotnet-aspire";
    }

    @Override
    public String getDisplayName() {
        return ".NET Aspire Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.CSHARP);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of(PATTERN);
    }

    @Override
    public int getPriority() {
        return 90;
    }

    @Override
    public boolean appliesTo(ScanContext context) {
        return !hosts(context).isEmpty();
    }

    @Override
    public ScanResult scan(ScanContext context) {
        Map<String, Component> containers = new LinkedHashMap<>();
        Set<Relationship> relationships = new LinkedHashSet<>();
        Set<String> servers = new LinkedHashSet<>();
        hosts(context).forEach((file, content) -> {
            Host host = new Host(context, file, containers, relationships);
            host.read(content);
            servers.addAll(host.servers);
        });
        // The databases matter, and not the server they are on
        relationships.stream().map(Relationship::targetId).forEach(servers::remove);
        servers.forEach(containers::remove);
        return ScanResult.of(getId(),
            new DeploymentFacts(List.copyOf(containers.values()), List.copyOf(relationships), null), List.of());
    }

    private Map<Path, String> hosts(ScanContext context) {
        Map<Path, String> hosts = new LinkedHashMap<>();
        // The host is a small project, so its name or the one of its directory usually says what it is
        context.findFiles(PATTERN).filter(file -> file.toString().contains("Host")).forEach(file -> {
            try {
                String content = readFileContent(file);
                if (BUILDER.matcher(content).find()) {
                    hosts.put(file, content);
                }
            } catch (IOException e) {
                log.debug("Failed to read {}", file);
            }
        });
        return hosts;
    }

    /** The resources of one host. */
    private static final class Host {
        private final ScanContext context;
        private final Path file;
        private final Map<String, Component> containers;
        private final Set<Relationship> relationships;
        /** Resource names by the variable that holds them, or an endpoint of them. */
        private final Map<String, String> resources = new LinkedHashMap<>();
        private final Set<String> servers = new LinkedHashSet<>();

        private Host(ScanContext context, Path file, Map<String, Component> containers, Set<Relationship> relationships) {
            this.context = context;
            this.file = file;
            this.containers = containers;
            this.relationships = relationships;
        }

        private void read(String content) {
            statements(COMMENT.matcher(content).replaceAll("")).forEach(this::readStatement);
        }

        private void readStatement(String statement) {
            Matcher receiver = RECEIVER.matcher(statement);
            String source = receiver.find() ? resources.get(receiver.group(1)) : null;
            boolean isDeclaration = false;
            Matcher added = ADD.matcher(statement);
            while (added.find()) {
                Optional<Component> container = container(added, source);
                if (container.isPresent()) {
                    source = container.get().name();
                    containers.putIfAbsent(source, container.get());
                    isDeclaration = true;
                }
            }
            Matcher endpoint = ENDPOINT.matcher(statement);
            if (source == null && endpoint.find()) {
                source = resources.get(endpoint.group(1));
            }
            if (source == null) {
                return;
            }
            addReferences(statement, source, isDeclaration);
            Matcher variable = VARIABLE.matcher(statement);
            if (variable.find()) {
                resources.put(variable.group(1), source);
            }
        }

        private Optional<Component> container(Matcher added, String parent) {
            String kind = added.group(1);
            String name = added.group(3);
            Map<String, String> metadata =
                Map.of(Deployment.SOURCE, AbstractPackageDependencyScanner.relativePath(context, file));
            if (CODE.matcher(kind).matches()) {
                String path = added.group(4) != null ? added.group(4).replace('\\', '/') : null;
                Path directory = path != null ? file.getParent().resolve(path).normalize() : project(added.group(2));
                if (directory != null && directory.toString().endsWith("proj")) {
                    directory = directory.getParent();
                }
                return Optional.of(new Component(name, name, ComponentType.UNKNOWN, null, null,
                    directory == null ? null : context.rootPath().relativize(directory).toString(), metadata));
            }
            if (PROXY.matcher(kind).matches()) {
                return Optional.of(new Component(name, name, ComponentType.API_GATEWAY, null, "YARP", null, metadata));
            }
            if (kind.equals("ExternalService")) {
                return Optional.of(new Component(name, name, ComponentType.EXTERNAL, null, null, null, metadata));
            }
            if (kind.equals("Container")) {
                return Optional.of(new Component(name, name, ComponentType.UNKNOWN, null, added.group(4), null, metadata));
            }
            if (kind.equals("Database") && parent != null && containers.containsKey(parent)) {
                servers.add(parent);
                return Optional.of(new Component(name, name, ComponentType.DATABASE, null,
                    containers.get(parent).technology(), null, metadata));
            }
            return Technology.ofImage(kind).map(technology ->
                new Component(name, name, technology.type(), null, technology.name(), null, metadata));
        }

        /** Finds the directory for a generated name such as "Projects.Orders_Api". */
        private Path project(String type) {
            if (type == null) {
                return null;
            }
            String name = type.substring(type.lastIndexOf('.') + 1);
            return context.findFiles("**/*.csproj")
                .filter(project -> project.getFileName().toString().replaceAll("\\.csproj$", "").replaceAll("\\W", "_").equals(name))
                .map(Path::getParent).findFirst().orElse(null);
        }

        private void addReferences(String statement, String source, boolean isDeclaration) {
            Set<String> variables = new LinkedHashSet<>();
            REFERENCE.matcher(statement).results().forEach(match -> variables.add(match.group(1)));
            if (isDeclaration) {
                // Later statements often only tell a service the addresses of its clients
                SETTING.matcher(statement).results().forEach(match -> variables.add(match.group(1)));
                if (containers.get(source).type() == ComponentType.API_GATEWAY) {
                    WORD.matcher(statement).results().forEach(match -> variables.add(match.group()));
                }
            }
            variables.stream().map(resources::get).filter(target -> target != null && !target.equals(source))
                .forEach(target -> relationships.add(new Relationship(source, target, RelationshipType.CALLS, null, null)));
        }

        /** Splits the code at semicolons, except for those in lambdas that are arguments. */
        private static List<String> statements(String code) {
            List<String> statements = new ArrayList<>();
            int depth = 0;
            int start = 0;
            boolean isText = false;
            for (int i = 0; i < code.length(); i++) {
                char c = code.charAt(i);
                if (c == '"' && (i == 0 || code.charAt(i - 1) != '\\')) {
                    isText = !isText;
                } else if (!isText && c == '(') {
                    depth++;
                } else if (!isText && c == ')') {
                    depth--;
                } else if (!isText && c == ';' && depth == 0) {
                    statements.add(code.substring(start, i));
                    start = i + 1;
                }
            }
            return statements;
        }
    }
}
