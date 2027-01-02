package com.docarchitect.core.scanner.deployment;

import com.docarchitect.core.model.ApiEndpoint;
import com.docarchitect.core.model.Component;
import com.docarchitect.core.model.ComponentType;
import com.docarchitect.core.model.Dependency;
import com.docarchitect.core.model.Deployment;
import com.docarchitect.core.model.MessageFlow;
import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.model.RelationshipType;
import com.docarchitect.core.model.Trace;
import com.docarchitect.core.scanner.DeploymentFacts;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ServiceDirectories;
import com.docarchitect.core.util.EventMap;
import com.docarchitect.core.util.HostReferences;
import com.docarchitect.core.util.SupportFiles;
import com.docarchitect.core.util.Technology;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Works out what runs when the system is deployed, and how the parts use each other.
 *
 * <p>Deployment files such as Docker Compose say it best. The code adds what they leave out: services that aren't
 * declared, databases and external systems that libraries connect to, messages, and HTTP calls.</p>
 *
 * <p>Nothing here depends on a technology. Services are connected by names that are the same in every language: the host
 * in a URL, the topic of an event, or the database in a deployment file.</p>
 */
public final class DeploymentBuilder {

    private static final Set<ComponentType> STORES =
        Set.of(ComponentType.DATABASE, ComponentType.CACHE, ComponentType.MESSAGE_BROKER);
    private static final Pattern CONFIG_FILE = Pattern.compile(
        "(application|bootstrap)[\\w.-]*\\.(ya?ml|properties)|appsettings[\\w.-]*\\.json|\\.env[\\w.-]*|settings\\.py|.*\\.conf"
            + "|(vite|vue|next|nuxt)\\.config\\.\\w+|proxy\\.conf\\.\\w+|environment[\\w.]*\\.ts|config\\.(ya?ml|json|toml)");
    private static final Pattern GATEWAY_LIBRARY = Pattern.compile("cloud-(starter-)?gateway|zuul|ocelot|yarp\\.reverseproxy");
    /** Jobs that run once before the service with the same code starts. */
    private static final Pattern JOB = Pattern.compile("migrat|init|seed|setup|prestart|fixture|e2e|playwright|tests?$");
    /** A database with the project's own image, such as "orders-db". */
    private static final Pattern DATABASE_NAME = Pattern.compile("(^|-)(db|database)$");
    private static final Pattern PUBLIC_HOST = Pattern.compile("[a-zA-Z][\\w-]*(\\.[\\w-]+)*");
    private static final Pattern KUBERNETES_FILE = Pattern.compile("^apiVersion:", Pattern.MULTILINE);
    private static final String SOURCE_EXTENSIONS = "js,jsx,mjs,ts,tsx,py,go,java,kt,cs,php,rb,rs,ex,exs,scala,cpp,lua";
    private static final Pattern URL_HOST = Pattern.compile("\\b\\w+://([a-zA-Z][\\w-]*)(?=[:/%\"'`${?\\s]|$)");
    /** Addresses without a scheme, such as "tcp(catalogue-db:3306)" and "payment:50051". */
    private static final Pattern HOST_AND_PORT = Pattern.compile(
        "[\"'`(@=]([a-zA-Z][\\w-]*):\\d{2,5}\\b|\\bHost(?:[nN]ame)?\\(\"([a-zA-Z][\\w-]*)\"\\)");
    /** The default of a setting with an address, such as {@code process.env.CART_HOST || 'cart'} and {@code getenv("CART_HOST", "cart")}. */
    private static final Pattern DEFAULT_HOST = Pattern.compile(
        "(?:HOST(?:NAME)?|ENDPOINT|ADDR(?:ESS)?|SERVER|SERVICE|UR[LI])[\"'`\\])]*\\s*(?:,|\\|\\||\\?\\?|\\?:|\\bor\\b)\\s*[\"'`]([a-zA-Z][\\w-]*)[\"'`]");
    private static final Pattern DOCKER_SETTING = Pattern.compile("^ENV\\s+(?:.*\\\\\\R)*.*", Pattern.MULTILINE);
    private static final String DOCKERFILE = "Dockerfile";
    private static final Pattern PUBLIC_URL = Pattern.compile("https?://([a-zA-Z0-9][\\w-]*(?:\\.[\\w-]+)+)((?:/[\\w./-]*)?)");
    /** The part of an endpoint that says that another system calls it. */
    private static final Pattern HOOK = Pattern.compile("(?i)(?:^|/)((?:[\\w-]*[_-])?(?:webhooks?|hooks?|callback)(?:[_-][\\w-]*)?)(?=/|$)");
    private static final Pattern SUBSCRIBER = Pattern.compile("(?i)webhook|web_hook");
    private static final Pattern ADDRESS_FIELD = Pattern.compile("(?i)url|endpoint|target_?address");
    private static final Pattern INLINE_COMMENT = Pattern.compile("(?:^|\\s)(?://|#|\\*|/\\*|<!--)\\s");
    private static final int MAX_TRACES = 5;
    private static final int MAX_TEXT = 160;
    private static final Pattern COMMENT_LINE = Pattern.compile("^\\s*#.*$", Pattern.MULTILINE);
    private static final Pattern COMMENT = Pattern.compile("\\s*(//|#|\\*|/\\*)");
    private static final int MIN_NAME_LENGTH = 3;
    private static final int MIN_PROCESSES = 3;

    /** A container while it is being put together. */
    private static final class Node {
        private final String id;
        private final String name;
        private ComponentType type;
        private String technology;
        private Path directory;
        private String source;
        private String image;
        private String description;
        private boolean hasUserInterface;
        private boolean isEntryPoint;
        /** Whether a deployment file makes it reachable from outside. */
        private boolean isPublic;
        /** Number of the scanner that declared it, or -1. */
        private int platform = -1;
        /** Components with the code of this container, including libraries from the same project. */
        private final Set<String> components = new HashSet<>();
        /** Ports on a developer's computer. */
        private final Set<Integer> ports = new HashSet<>();
        /** Names that other containers use. */
        private final Set<String> hosts = new TreeSet<>();

        private Node(String name, ComponentType type, String technology) {
            this.id = key(name);
            this.name = name;
            this.type = type;
            this.technology = technology;
            this.hosts.add(name);
        }

        private boolean hasCode() {
            return directory != null;
        }

        private boolean isMentioned(String content) {
            return hosts.stream().anyMatch(host -> HostReferences.mentions(content, host));
        }
    }

    private record Link(String source, String target, RelationshipType type) {}

    private record Detail(String description, String technology) {}

    private final ScanContext context;
    private final String projectName;
    private final Path root;
    private final ServiceDirectories directories;
    private final List<Component> components;
    private final Map<String, Component> componentsById;
    private final List<Relationship> relationships;
    private final List<Dependency> dependencies;
    private final List<MessageFlow> flows;
    private final List<ApiEndpoint> endpoints;
    private final List<DataEntity> entities;
    private final Set<Trace> traces = new LinkedHashSet<>();
    private final Map<String, Node> nodes = new LinkedHashMap<>();
    private final Map<Link, Detail> links = new LinkedHashMap<>();
    /** Containers by other names, because deployment files for different platforms can use different ones. */
    private final Map<String, Node> aliases = new HashMap<>();

    private DeploymentBuilder(
        ScanContext context, String projectName, ServiceDirectories directories, List<Component> components, List<Relationship> relationships,
        List<Dependency> dependencies, List<MessageFlow> flows, List<ApiEndpoint> endpoints, List<DataEntity> entities
    ) {
        this.entities = entities;
        this.projectName = projectName;
        this.context = context;
        this.root = context.rootPath().toAbsolutePath().normalize();
        this.directories = directories;
        this.components = components;
        this.componentsById = components.stream().collect(Collectors.toMap(Component::id, c -> c, (first, second) -> first));
        this.relationships = relationships;
        this.dependencies = dependencies;
        this.flows = flows;
        this.endpoints = endpoints;
    }

    /**
     * Combines deployment files and code.
     *
     * @param context gives the files of the project
     * @param directories tells which files belong to which service
     * @param projectName name of the system, for projects with a single part
     * @param facts what the scanners of all technologies found. Declared containers with the type {@link ComponentType#UNKNOWN} are resolved by
     *     their directory, name or image, which is their technology
     * @param components all components, with directories relative to the project
     * @param relationships relationships between the components
     * @param dependencies libraries of the components
     * @param flows message flows with their files
     * @param endpoints API endpoints of the components
     * @param entities tables and collections
     * @return the deployment; empty if the project has no code
     */
    public static Deployment build(
        ScanContext context, ServiceDirectories directories, String projectName, List<DeploymentFacts> facts,
        List<Component> components, List<Relationship> relationships, List<Dependency> dependencies, List<MessageFlow> flows,
        List<ApiEndpoint> endpoints, List<DataEntity> entities
    ) {
        DeploymentBuilder builder =
            new DeploymentBuilder(context, projectName, directories, components, relationships, dependencies, flows, endpoints, entities);
        Collection<RunnableCode> units = RunnableCode.group(
            facts.stream().flatMap(fact -> fact.evidence().stream()).toList(), directories);
        builder.addDeclared(facts, units);
        builder.mergePlatforms();
        builder.mergeProcesses();
        builder.addUndeclared(units, projectName);
        builder.assignComponents();
        builder.addDeclaredLinks(facts);
        builder.addConfiguredLinks();
        builder.addLinksInCode();
        builder.addCalls();
        builder.addResources(facts);
        builder.addMessages();
        builder.addStoresAndExternalSystems();
        builder.addAddresses();
        builder.addWebhooks();
        builder.addProcesses(facts);
        builder.markEntryPoints();
        return builder.result();
    }

    // ==================== What runs ====================

    private void addDeclared(List<DeploymentFacts> facts, Collection<RunnableCode> units) {
        // The same service can be in several files, such as an override for development
        Map<String, List<Component>> byName = new LinkedHashMap<>();
        Map<String, Integer> platforms = new HashMap<>();
        for (int i = 0; i < facts.size(); i++) {
            for (Component container : facts.get(i).containers()) {
                byName.computeIfAbsent(key(container.name()), key -> new ArrayList<>()).add(container);
                platforms.putIfAbsent(key(container.name()), i);
            }
        }
        byName.values().forEach(same -> {
            Component first = same.getFirst();
            String image = same.stream().map(Component::technology).filter(text -> text != null).findFirst().orElse(null);
            Optional<Path> directory = same.stream().map(Component::repository).filter(path -> path != null)
                .map(path -> root.resolve(path).normalize()).findFirst();
            ComponentType type = same.stream().map(Component::type).filter(t -> t != ComponentType.UNKNOWN).findFirst()
                .orElse(ComponentType.UNKNOWN);
            String platform = same.stream().map(container -> container.metadata().get(DeploymentFacts.PLATFORM)).filter(text -> text != null).findFirst().orElse(null);
            Node node;
            if (type != ComponentType.UNKNOWN) {
                // One file can name the product, while another one only has the project's own image
                String product = same.stream().filter(container -> container.type() == type).map(Component::technology)
                    .filter(text -> text != null).findFirst().orElse(image);
                node = new Node(first.name(), type, product);
                directory.flatMap(path -> unit(units, path)).ifPresent(unit -> use(node, unit));
            } else {
                Optional<RunnableCode> unit = directory.flatMap(path -> unit(units, path))
                    .filter(code -> !isProduct(first.name()))
                    .or(() -> unitByName(units, first.name(), image));
                if (unit.isPresent()) {
                    if (JOB.matcher(key(first.name())).find()) {
                        return;
                    }
                    node = new Node(first.name(), ComponentType.SERVICE, null);
                    use(node, unit.get());
                } else {
                    String description = image == null ? first.name() : image;
                    if (Technology.isTool(description) || Technology.isTool(first.name()) || image == null && directory.isEmpty() && platform == null) {
                        return;
                    }
                    Technology technology = Technology.ofImage(description).filter(known -> image != null || isProduct(first.name()))
                        .orElse(new Technology(platform != null ? platform : image == null ? "Docker" : Technology.imageName(image),
                            DATABASE_NAME.matcher(key(first.name())).find() ? ComponentType.DATABASE : ComponentType.SERVICE));
                    node = new Node(first.name(), technology.type(), technology.name());
                    if (technology.type() == ComponentType.SERVICE) {
                        // Nothing here knows the program, but the image is built from this directory
                        node.directory = directory.filter(path -> !path.equals(root) && Files.exists(path.resolve(DOCKERFILE))).orElse(null);
                    }
                }
            }
            node.image = image;
            node.source = first.metadata().get(Deployment.SOURCE);
            same.stream().map(container -> container.metadata().get(DeploymentFacts.PORTS)).filter(ports -> ports != null)
                .flatMap(ports -> Stream.of(ports.split(","))).map(Integer::valueOf).forEach(node.ports::add);
            same.stream().map(container -> container.metadata().get(DeploymentFacts.HOSTS)).filter(hosts -> hosts != null)
                .flatMap(hosts -> Stream.of(hosts.split(","))).forEach(node.hosts::add);
            node.isPublic = !STORES.contains(node.type)
                && same.stream().anyMatch(container -> container.metadata().containsKey(Deployment.ENTRY_POINT));
            node.platform = platforms.get(node.id);
            nodes.put(node.id, node);
        });
    }

    /** Finds containers that are in the files of two platforms with different names, such as Docker Compose and Kubernetes. */
    private void mergePlatforms() {
        List<Node> declared = List.copyOf(nodes.values());
        Set<Node> merged = new HashSet<>();
        for (Node node : declared) {
            declared.stream().filter(other -> other.platform < node.platform && !merged.contains(other))
                // One platform can run the same code twice, for example as a worker
                .filter(other -> aliases.values().stream().noneMatch(taken -> taken == other))
                .filter(other -> node.hasCode() ? node.directory.equals(other.directory) : isOnlyStore(node) && isOnlyStore(other)
                    && family(node).equals(family(other)))
                .findFirst().ifPresent(other -> {
                    merged.add(node);
                    aliases.put(node.id, other);
                    other.hosts.addAll(node.hosts);
                    other.ports.addAll(node.ports);
                    other.isPublic |= node.isPublic;
                    nodes.remove(node.id);
                });
        }
    }

    /** Combines containers with the same image, which are one application that runs as several processes. */
    private void mergeProcesses() {
        nodes.values().stream().filter(node -> node.type == ComponentType.SERVICE && !node.hasCode() && node.image != null)
            .collect(Collectors.groupingBy(node -> node.image, TreeMap::new, Collectors.toList()))
            .values().stream().filter(same -> same.size() >= MIN_PROCESSES).forEach(same -> {
                Node main = same.stream().min(Comparator.comparing((Node node) -> node.name.length())
                    .thenComparing(node -> node.name)).orElseThrow();
                main.description = same.size() + " containers with the same image: "
                    + same.stream().map(node -> node.name).sorted().collect(Collectors.joining(", "));
                same.stream().filter(node -> node != main).forEach(node -> {
                    aliases.put(node.id, main);
                    main.hosts.addAll(node.hosts);
                    main.ports.addAll(node.ports);
                    main.isPublic |= node.isPublic;
                    nodes.remove(node.id);
                });
            });
    }

    private boolean isOnlyStore(Node node) {
        return STORES.contains(node.type) && node.technology != null && nodes.values().stream()
            .filter(other -> other.platform == node.platform && other.technology != null && family(node).equals(family(other))).count() == 1;
    }

    /** MariaDB often stands in for MySQL on a developer's computer. */
    private static String family(Node node) {
        return "MariaDB".equals(node.technology) ? "MySQL" : node.technology;
    }

    private Node named(String name) {
        return nodes.getOrDefault(key(name), aliases.get(key(name)));
    }

    /** Databases are often built from a Dockerfile in a directory that also has code. */
    private static boolean isProduct(String name) {
        return Technology.ofImage(name).filter(technology -> STORES.contains(technology.type()))
            .filter(technology -> key(technology.name()).startsWith(key(name))).isPresent();
    }

    private static void use(Node node, RunnableCode unit) {
        node.directory = unit.directory;
        node.technology = unit.technology() != null ? unit.technology() : node.technology;
        node.hasUserInterface = unit.hasUserInterface();
    }

    /** Finds the code in a directory, or below it if there is only one candidate. */
    private static Optional<RunnableCode> unit(Collection<RunnableCode> units, Path directory) {
        List<RunnableCode> below = units.stream().filter(unit -> unit.canRun())
            .filter(unit -> unit.directory.startsWith(directory)).toList();
        return below.stream().filter(unit -> unit.directory.equals(directory)).findFirst()
            .or(() -> below.size() == 1 ? Optional.of(below.getFirst()) : Optional.empty());
    }

    private static Optional<RunnableCode> unitByName(Collection<RunnableCode> units, String name, String image) {
        String imageKey = image == null ? "" : key(Technology.imageName(image));
        return units.stream().filter(unit -> unit.canRun())
            .filter(unit -> {
                List<String> names = List.of(key(unit.name), key(unit.directory.getFileName().toString()));
                return names.contains(key(name)) || names.stream().anyMatch(unitName ->
                    unitName.length() > MIN_NAME_LENGTH && (imageKey.equals(unitName) || imageKey.endsWith("-" + unitName)));
            }).findFirst().or(() -> {
                // The image can also have the shorter name, such as "petclinic" for "spring-petclinic"
                List<RunnableCode> longer = units.stream().filter(RunnableCode::canRun)
                    .filter(unit -> imageKey.length() > MIN_NAME_LENGTH && key(unit.name).endsWith("-" + imageKey)).toList();
                return longer.size() == 1 ? Optional.of(longer.getFirst()) : Optional.empty();
            });
    }

    private void addUndeclared(Collection<RunnableCode> units, String projectName) {
        Set<Path> known = nodes.values().stream().map(node -> node.directory).collect(Collectors.toSet());
        List<RunnableCode> others = units.stream().filter(unit -> !known.contains(unit.directory)).toList();
        others.stream().filter(RunnableCode::isService).forEach(this::add);
        if (nodes.values().stream().noneMatch(Node::hasCode)) {
            others.stream().filter(RunnableCode::canRun).forEach(this::add);
        }
        if (nodes.values().stream().noneMatch(Node::hasCode) && !components.isEmpty()) {
            // Nothing says how the code runs, so the project is one part
            Node node = new Node(projectName, ComponentType.SERVICE, components.stream().map(Component::technology)
                .filter(technology -> technology != null).findFirst().orElse(null));
            node.directory = root;
            nodes.put(node.id, node);
        }
    }

    private void add(RunnableCode unit) {
        String name = nodes.containsKey(key(unit.name))
            ? unit.name + " (" + root.relativize(unit.directory).toString().replace('\\', '/') + ")" : unit.name;
        Node node = new Node(name, ComponentType.SERVICE, null);
        use(node, unit);
        nodes.put(node.id, node);
    }

    // ==================== Code of each container ====================

    private void assignComponents() {
        Map<String, Set<String>> uses = new HashMap<>();
        relationships.stream().filter(relationship -> relationship.type() == RelationshipType.DEPENDS_ON)
            .filter(relationship -> componentsById.containsKey(relationship.targetId()))
            .forEach(relationship -> uses.computeIfAbsent(relationship.sourceId(), key -> new LinkedHashSet<>())
                .add(relationship.targetId()));
        Set<Path> containerDirectories = codeNodes().map(node -> node.directory).collect(Collectors.toSet());
        for (Node node : codeNodes().toList()) {
            List<String> open = new ArrayList<>(components.stream()
                .filter(component -> component.repository() != null)
                .filter(component -> node.directory.equals(owner(component, containerDirectories)))
                .map(Component::id).toList());
            if (components.stream().noneMatch(component -> isIn(component, node.directory))) {
                // Some scanners only know the whole project
                components.stream().filter(component -> component.repository() == null).map(Component::id).forEach(open::add);
            }
            while (!open.isEmpty()) {
                String id = open.removeLast();
                if (node.components.add(id)) {
                    uses.getOrDefault(id, Set.of()).stream()
                        .filter(target -> !containerDirectories.contains(directory(componentsById.get(target)))).forEach(open::add);
                }
            }
            if (dependencies(node).anyMatch(dependency -> GATEWAY_LIBRARY.matcher(dependency.artifactId().toLowerCase(Locale.ROOT)).find())) {
                node.type = ComponentType.API_GATEWAY;
            }
        }
    }

    private boolean isIn(Component component, Path directory) {
        return directory.equals(directory(component));
    }

    private Path directory(Component component) {
        return component.repository() == null ? null : root.resolve(component.repository()).normalize();
    }

    /** A library next to the services belongs to the services that use it, and not to the directory above. */
    private Path owner(Component component, Set<Path> containerDirectories) {
        Path start = directory(component);
        if (!component.repository().equals(component.metadata().get("file")) && !component.metadata().containsKey("fullyQualifiedName") && !component.metadata().containsKey("appName")) {
            return start;
        }
        for (Path directory = start; directory != null; directory = directory.getParent()) {
            if (containerDirectories.contains(directory)) {
                return directory;
            }
        }
        return null;
    }

    private Stream<Node> codeNodes() {
        return nodes.values().stream().filter(Node::hasCode);
    }

    /** Returns the containers with a component: its own one, or all that use it as a library. */
    private List<Node> containersOf(String componentId) {
        return codeNodes().filter(node -> node.components.contains(componentId)).toList();
    }

    // ==================== How the containers use each other ====================

    private void addDeclaredLinks(List<DeploymentFacts> facts) {
        facts.forEach(deployment -> {
            Map<String, String> names = deployment.containers().stream()
                .collect(Collectors.toMap(Component::id, Component::name, (first, second) -> first));
            deployment.relationships().forEach(relationship -> {
                Node source = named(names.getOrDefault(relationship.sourceId(), relationship.sourceId()));
                Node target = named(names.getOrDefault(relationship.targetId(), relationship.targetId()));
                if (source != null && target != null) {
                    boolean isStore = STORES.contains(target.type);
                    // "Starts after" only means "uses" for databases and the like
                    if (isStore || relationship.type() == RelationshipType.CALLS) {
                        link(source, target, isStore ? RelationshipType.USES : RelationshipType.CALLS, null,
                            isStore ? null : relationship.technology());
                    }
                }
            });
        });
    }

    /** Finds the names of other containers in configuration files. */
    private void addConfiguredLinks() {
        // On a developer's computer, services often find each other by port
        context.findFiles("**/*").filter(file -> CONFIG_FILE.matcher(file.getFileName().toString()).matches()
            || file.endsWith("launchSettings.json")).forEach(file -> {
                Path directory = directories.directoryOf(file);
                codeNodes().filter(node -> node.directory.equals(directory)).toList()
                    .forEach(node -> node.ports.addAll(HostReferences.ownPorts(read(file))));
            });
        Map<Path, List<Node>> nodesByDirectory = codeNodes().collect(Collectors.groupingBy(node -> node.directory));
        List<Node> proxies = nodes.values().stream()
            .filter(node -> node.type == ComponentType.API_GATEWAY && !node.hasCode()).toList();
        context.findFiles("**/*").forEach(file -> {
            String fileName = file.getFileName().toString();
            String baseName = fileName.replaceAll("\\.(ya?ml|properties)$", "");
            // A configuration server has a file for each service
            Node named = baseName.equals(fileName) ? null : nodes.get(key(baseName));
            List<Node> sources;
            if (named != null && named.hasCode()) {
                sources = List.of(named);
            } else if (fileName.equals(DOCKERFILE)) {
                sources = nodesByDirectory.getOrDefault(directories.directoryOf(file), List.of());
            } else if (!CONFIG_FILE.matcher(fileName).matches() || file.toString().replace('\\', '/').matches(".*/resources/.+/.*")) {
                return;
            } else if (fileName.endsWith(".conf")) {
                sources = proxies.size() == 1 ? proxies : List.of();
            } else {
                sources = nodesByDirectory.getOrDefault(directories.directoryOf(file), List.of());
            }
            String text = sources.isEmpty() ? "" : COMMENT_LINE.matcher(read(file)).replaceAll("");
            String content = !fileName.equals(DOCKERFILE) ? text
                : DOCKER_SETTING.matcher(text).results().map(MatchResult::group).collect(Collectors.joining("\n"));
            // Deployment files have their own scanners
            if (!sources.isEmpty() && !KUBERNETES_FILE.matcher(content).find()) {
                Set<Integer> localPorts = HostReferences.localPorts(content);
                nodes.values().stream().filter(target -> target.isMentioned(content)
                        || target.ports.stream().anyMatch(port -> localPorts.contains(port) && isUnique(port))).toList()
                    .forEach(target -> sources.forEach(source -> {
                        trace(source, target, Trace.Kind.SETTING, target.name, file, lineOf(content, target));
                        link(source, target, STORES.contains(target.type) ? RelationshipType.USES : RelationshipType.CALLS, null,
                            STORES.contains(target.type) ? null : "HTTP");
                    }));
            }
        });
    }

    /** Finds URLs with the name of another container in code of any language, such as "http://catalogue/tags". */
    private void addLinksInCode() {
        Map<String, Node> nodesByHost = new HashMap<>();
        nodes.values().forEach(node -> node.hosts.forEach(host -> nodesByHost.putIfAbsent(host.toLowerCase(Locale.ROOT), node)));
        Map<Path, List<Node>> nodesByDirectory = codeNodes().collect(Collectors.groupingBy(node -> node.directory));
        context.findFiles("**/*.{" + SOURCE_EXTENSIONS + "}").forEach(file -> {
            List<Node> sources = nodesAround(directories.directoryOf(file), nodesByDirectory);
            if (sources.isEmpty()) {
                return;
            }
            List<String> lines = read(file).lines().toList();
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                int number = i + 1;
                if (COMMENT.matcher(line).lookingAt()) {
                    continue;
                }
                Stream.of(URL_HOST, HOST_AND_PORT, DEFAULT_HOST).flatMap(pattern -> pattern.matcher(line).results())
                    .map(url -> url.group(url.groupCount()) != null ? url.group(url.groupCount()) : url.group(1))
                    .map(host -> nodesByHost.get(host.toLowerCase(Locale.ROOT)))
                    .filter(target -> target != null).forEach(target -> {
                        boolean isStore = STORES.contains(target.type);
                        sources.forEach(source -> {
                            trace(source, target, Trace.Kind.CODE, line.strip(), file, number);
                            link(source, target, isStore ? RelationshipType.USES : RelationshipType.CALLS, null, isStore ? null : "HTTP");
                        });
                    });
            }
        });
    }

    /** The image of a service can be in a directory above its code, such as "ratings/Dockerfile" and "ratings/html/composer.json". */
    private List<Node> nodesAround(Path directory, Map<Path, List<Node>> nodesByDirectory) {
        for (Path path = directory; path != null && path.startsWith(root) && (path.equals(directory) || !path.equals(root)); path = path.getParent()) {
            if (nodesByDirectory.containsKey(path)) {
                return nodesByDirectory.get(path);
            }
        }
        return List.of();
    }

    private boolean isUnique(int port) {
        return nodes.values().stream().filter(node -> node.ports.contains(port)).count() == 1;
    }

    private void addCalls() {
        Map<String, Node> nodesByName = new HashMap<>();
        codeNodes().forEach(node -> {
            nodesByName.putIfAbsent(key(directories.nameOf(node.directory)), node);
            nodesByName.putIfAbsent(key(node.directory.getFileName().toString()), node);
        });
        nodes.values().forEach(node -> node.hosts.forEach(host -> nodesByName.putIfAbsent(key(host), node)));
        nodesByName.putAll(aliases);
        nodesByName.putAll(nodes);
        for (Relationship call : relationships) {
            if (call.type() != RelationshipType.CALLS) {
                continue;
            }
            Component component = componentsById.get(call.targetId());
            String name = component != null ? component.name() : call.targetId();
            for (Node source : containersOf(call.sourceId())) {
                Node target = nodesByName.get(key(name));
                if (target == null) {
                    List<Node> owners = containersOf(call.targetId());
                    target = owners.size() == 1 ? owners.getFirst() : null;
                }
                if (target == null && PUBLIC_HOST.matcher(name).matches()) {
                    target = shared(name, ComponentType.EXTERNAL, null);
                }
                if (target != null) {
                    link(source, target, RelationshipType.CALLS, null, "HTTP");
                }
            }
        }
    }

    private void addMessages() {
        Map<Link, Set<String>> topics = new LinkedHashMap<>();
        Map<String, Node> queues = new TreeMap<>();
        for (EventMap.Event event : EventMap.create(flows, components).events()) {
            Map.of(RelationshipType.PUBLISHES, event.senders(), RelationshipType.SUBSCRIBES, event.receivers())
                .forEach((type, participants) -> participants.forEach(participant -> participant.files().stream()
                    .flatMap(file -> containersWith(file).stream()).distinct()
                    .forEach(node -> {
                        Node broker = queues.computeIfAbsent(event.broker(), name -> broker(name, node));
                        topics.computeIfAbsent(new Link(node.id, broker.id, type), key -> new TreeSet<>()).add(event.name());
                    })));
        }
        topics.forEach((link, names) -> {
            links.remove(new Link(link.source(), link.target(), RelationshipType.USES));
            String count = names.size() + (names.size() == 1 ? " event" : " events");
            links.put(link, new Detail(count, nodes.get(link.target()).technology));
        });
    }

    private List<Node> containersWith(String file) {
        Path directory = directories.directoryOf(Path.of(file));
        List<Node> own = codeNodes().filter(node -> node.directory.equals(directory)).toList();
        if (!own.isEmpty()) {
            return own.subList(0, 1);
        }
        return components.stream().filter(component -> isIn(component, directory))
            .flatMap(component -> containersOf(component.id()).stream()).distinct().toList();
    }

    private Node broker(String name, Node user) {
        Optional<Technology> technology = name.equals("sidekiq")
            ? Optional.of(new Technology("Redis", ComponentType.CACHE)) : Technology.ofImage(name);
        List<Node> brokers = nodes.values().stream().filter(node -> technology
            .map(known -> known.name().equals(node.technology)).orElse(node.type == ComponentType.MESSAGE_BROKER)).toList();
        if (!brokers.isEmpty()) {
            return brokers.stream().filter(node -> isLinked(user, node)).findFirst().orElse(brokers.getFirst());
        }
        if (technology.isPresent()) {
            return shared(technology.get().name(), technology.get().type(), technology.get().name());
        }
        // A library such as Celery can use several brokers
        return technologies(user).stream().filter(used -> used.type() == ComponentType.MESSAGE_BROKER)
            .findFirst().map(used -> shared(used.name(), used.type(), used.name()))
            .or(() -> nodes.values().stream().filter(node -> node.type == ComponentType.CACHE && isLinked(user, node)).findFirst())
            .orElseGet(() -> shared(switch (name) {
                case "event-bus" -> "Event bus";
                case "celery" -> "Celery queue";
                default -> name;
            }, ComponentType.MESSAGE_BROKER, null));
    }

    private Stream<Dependency> dependencies(Node node) {
        // Some scanners use the name of the component if two build files describe the same one
        Set<String> names = node.components.stream().map(id -> componentsById.get(id).name()).collect(Collectors.toSet());
        return dependencies.stream().filter(dependency -> node.components.contains(dependency.sourceComponentId())
            || !componentsById.containsKey(dependency.sourceComponentId()) && names.contains(dependency.sourceComponentId()));
    }

    private Set<Technology> technologies(Node node) {
        return dependencies(node).filter(Dependency::direct).map(Technology::ofLibrary).flatMap(Optional::stream)
            .collect(Collectors.toCollection(() -> new TreeSet<>(Comparator.comparing(Technology::name))));
    }

    private List<Node> nodesIn(String directory) {
        Path path = root.resolve(directory).normalize();
        return codeNodes().filter(node -> node.directory.equals(path)).toList();
    }

    /** Adds what the configuration of the code says, which is more exact than its libraries. */
    private void addResources(List<DeploymentFacts> facts) {
        facts.stream().flatMap(deployment -> deployment.resources().stream()).forEach(resource ->
            nodesIn(resource.directory()).forEach(node -> {
                if (resource.type() == ComponentType.EXTERNAL && resource.name().contains(".")) {
                    String system = ExternalSystems.ofHost(resource.name());
                    if (!isOwn(system)) {
                        link(node, external(system), RelationshipType.USES, null, null);
                    }
                    return;
                }
                if (resource.type() == ComponentType.EXTERNAL) {
                    link(node, shared(resource.name(), resource.type(), resource.technology()), RelationshipType.USES, null, null);
                    return;
                }
                Technology technology = new Technology(resource.technology(), resource.type());
                boolean isReplaced = technology.isEmbedded() && nodes.values().stream().anyMatch(other -> isLinked(node, other)
                    && other.type == ComponentType.DATABASE && new Technology(other.technology, other.type).isRelational());
                if (!isReplaced) {
                    link(node, store(node, resource), RelationshipType.USES, null, null);
                }
            }));
    }

    private Node store(Node node, DeploymentFacts.Resource resource) {
        List<Node> declared = nodes.values().stream()
            .filter(other -> other.source != null && resource.technology().equals(other.technology)).toList();
        if (!declared.isEmpty()) {
            return declared.stream().filter(other -> resource.name() != null && other.id.equals(key(resource.name()))).findFirst()
                .or(() -> declared.stream().filter(other -> isLinked(node, other)).findFirst())
                .orElseGet(() -> closest(node, declared));
        }
        if (resource.name() == null) {
            return shared(resource.type() == ComponentType.DATABASE ? node.name + " database" : resource.technology(),
                resource.type(), resource.technology());
        }
        // Another service can use the same name for its own database
        String name = nodes.containsKey(key(resource.name())) ? node.name + " " + resource.name() : resource.name();
        return shared(name, resource.type(), resource.technology());
    }

    /** Adds processes with the same code as a service. They use its main database, and the servers for queues. */
    private void addProcesses(List<DeploymentFacts> facts) {
        facts.stream().flatMap(deployment -> deployment.processes().stream()).forEach(process -> {
            List<Node> services = nodesIn(process.directory());
            // Deployment files that start the code more than once already say which processes there are
            if (services.size() != 1) {
                return;
            }
            Node service = services.getFirst();
            Node node = shared(service.name + " " + process.name(), ComponentType.SERVICE, process.technology());
            if (process.isServer()) {
                link(service, node, RelationshipType.CALLS, null, "HTTP");
                return;
            }
            List<Node> stores = links.keySet().stream().filter(link -> link.source().equals(service.id))
                .map(link -> nodes.get(link.target())).filter(target -> STORES.contains(target.type)).distinct().toList();
            Stream.concat(stores.stream().filter(store -> store.type == ComponentType.DATABASE).limit(1),
                    stores.stream().filter(store -> store.type != ComponentType.DATABASE))
                .forEach(store -> link(node, store, RelationshipType.USES, null, null));
        });
    }

    private void addStoresAndExternalSystems() {
        for (Node node : codeNodes().toList()) {
            Set<Technology> technologies = technologies(node);
            addRelationalDatabase(node, technologies.stream().filter(Technology::isRelational).toList());
            technologies.stream().filter(technology -> !technology.isRelational()).forEach(technology -> {
                List<Node> same = nodes.values().stream().filter(other -> technology.name().equals(other.technology)).toList();
                if (same.stream().anyMatch(other -> isLinked(node, other))) {
                    return;
                }
                List<Node> candidates = same.stream()
                    .filter(other -> other.source != null || !technology.name().equals("MongoDB")).toList();
                if (technology.type() == ComponentType.EXTERNAL && candidates.isEmpty()) {
                    link(node, shared(technology.name(), technology.type(), null), RelationshipType.USES, null, null);
                } else if (candidates.isEmpty()) {
                    // Services usually have their own document database, but share the rest
                    String name = technology.name().equals("MongoDB") ? node.name + " database" : technology.name();
                    link(node, shared(name, technology.type(), technology.name()), RelationshipType.USES, null, null);
                } else {
                    link(node, closest(node, candidates), RelationshipType.USES, null, null);
                }
            });
        }
    }

    /** Finds the systems on the internet that the code calls, such as "https://graph.facebook.com/v18.0". */
    private void addAddresses() {
        Map<Path, List<Node>> nodesByDirectory = codeNodes().collect(Collectors.groupingBy(node -> node.directory));
        context.findFiles("**/*.{" + SOURCE_EXTENSIONS + ",properties,yml,yaml,json}").forEach(file -> {
            String name = file.getFileName().toString();
            boolean isSetting = name.matches(".*\\.(properties|ya?ml|json)");
            if (isSetting && !CONFIG_FILE.matcher(name).matches() || name.contains(".min.") || SupportFiles.matches(root.relativize(file.toAbsolutePath().normalize()).toString())) {
                return;
            }
            List<Node> sources = nodesAround(directories.directoryOf(file), nodesByDirectory);
            String content = sources.isEmpty() ? "" : read(file);
            if (!content.contains("://") || name.endsWith(".js") && isPacked(content)) {
                return;
            }
            List<String> lines = content.lines().toList();
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                int number = i + 1;
                if (!line.contains("://") || COMMENT.matcher(line).lookingAt()) {
                    continue;
                }
                PUBLIC_URL.matcher(line).results().filter(url -> !INLINE_COMMENT.matcher(line.substring(0, url.start())).find())
                    .forEach(url -> ExternalSystems.ofAddress(url.group(1), url.group(2)).filter(system -> !isOwn(system)).ifPresent(system -> sources.forEach(source -> {
                    Node target = external(system);
                    // A browser also calls addresses of the system itself
                    if (target.type == ComponentType.EXTERNAL) {
                        trace(source, target, isSetting ? Trace.Kind.SETTING : Trace.Kind.CODE, url.group(), file, number);
                        if (!isLinked(source, target)) {
                            link(source, target, RelationshipType.CALLS, null, "HTTP");
                        }
                    }
                })));
            }
        });
    }

    /** Code that a tool wrote for browsers has very long lines. */
    private static boolean isPacked(String content) {
        return content.length() > 20_000 && content.length() / (1 + content.chars().filter(c -> c == '\n').count()) > 300;
    }

    /** The site of the product itself isn't another system. */
    private boolean isOwn(String system) {
        String name = key(system).replace("-", "");
        return Stream.of(projectName, root.getFileName().toString()).map(text -> key(text).replace("-", ""))
            .anyMatch(own -> own.equals(name) || own.length() > MIN_NAME_LENGTH && name.startsWith(own) || name.length() > MIN_NAME_LENGTH + 1 && own.startsWith(name));
    }

    private Node external(String name) {
        return shared(name, ComponentType.EXTERNAL, null);
    }

    /** Finds endpoints that other systems call, and systems of customers that this one calls. */
    private void addWebhooks() {
        for (ApiEndpoint endpoint : endpoints) {
            Matcher hook = HOOK.matcher(endpoint.path());
            if (!hook.find()) {
                continue;
            }
            boolean isWebhook = hook.group(1).toLowerCase(Locale.ROOT).contains("hook");
            Optional<String> system = Stream.of(endpoint.path().substring(hook.end(1)), endpoint.path().substring(0, hook.start(1)))
                .map(text -> text.replaceAll("[:{<][^/]*", "")).flatMap(text -> ExternalSystems.ofWord(text, false).or(() ->
                    isWebhook && !text.contains("/api/") ? ExternalSystems.ofWord(text, true) : Optional.empty()).stream()).findFirst();
            // "POST /webhooks/:id" manages webhooks, and "POST /webhooks/orders" receives one
            boolean isReceiver = isWebhook && endpoint.method().equalsIgnoreCase("POST")
                && endpoint.path().substring(hook.end(1)).matches("/[a-z][\\w-]+.*") && endpoint.path().substring(0, hook.start(1)).matches("/?");
            if (system.isEmpty() && !isReceiver) {
                continue;
            }
            Component component = componentsById.get(endpoint.componentId());
            String file = component == null ? null : Stream.of("file", "filePath", "sourceFile")
                .map(component.metadata()::get).filter(path -> path != null).findFirst().orElse(null);
            serverOf(endpoint.componentId()).forEach(node -> {
                if (node.type == ComponentType.SERVICE || node.type == ComponentType.API_GATEWAY) {
                    Node source = external(system.orElse(ExternalSystems.SENDERS));
                    traces.add(new Trace(source.id, node.id, isWebhook ? Trace.Kind.WEBHOOK_IN : Trace.Kind.SIGN_IN, endpoint.method() + " " + endpoint.path(), file, 0));
                    link(source, node, RelationshipType.CALLS, isWebhook ? "webhooks" : "sign-in", "HTTP");
                }
            });
        }
        entities.stream().filter(entity -> SUBSCRIBER.matcher(entity.name() + " " + entity.componentId() + " " + entity.description()).find())
            .filter(entity -> Set.of("table", "collection").contains(entity.type()))
            .forEach(entity -> entity.fields().stream().filter(field -> ADDRESS_FIELD.matcher(field.name()).find()).findFirst().ifPresent(field ->
                containersWithEntity(entity).forEach(node -> {
                    Node target = external(ExternalSystems.RECEIVERS);
                    traces.add(new Trace(node.id, target.id, Trace.Kind.WEBHOOK_OUT, entity.name() + "." + field.name(), entity.source(), 0));
                    link(node, target, RelationshipType.CALLS, "webhooks", "HTTP");
                })));
    }

    /** Workers often have the same code as the server, but only the server has a port. */
    private List<Node> serverOf(String componentId) {
        List<Node> known = containersOf(componentId);
        List<Node> all = known.isEmpty() && codeNodes().count() == 1 ? codeNodes().toList() : known;
        List<Node> servers = all.stream().filter(node -> !node.ports.isEmpty()).toList();
        return servers.isEmpty() ? all.stream().limit(1).toList() : servers;
    }

    private List<Node> containersWithEntity(DataEntity entity) {
        return entity.source() != null ? containersWith(entity.source()) : codeNodes().count() == 1 ? codeNodes().toList() : List.of();
    }

    private void trace(Node source, Node target, Trace.Kind kind, String text, Path file, int line) {
        String path = root.relativize(file.toAbsolutePath().normalize()).toString().replace('\\', '/');
        long same = traces.stream().filter(trace -> trace.sourceId().equals(source.id) && trace.targetId().equals(target.id) && trace.kind() == kind).count();
        if (source != target && same < MAX_TRACES) {
            traces.add(new Trace(source.id, target.id, kind, text.length() > MAX_TEXT ? text.substring(0, MAX_TEXT) + "..." : text, path, line));
        }
    }

    private static int lineOf(String content, Node target) {
        List<String> lines = content.lines().toList();
        for (int i = 0; i < lines.size(); i++) {
            if (target.isMentioned(lines.get(i))) {
                return i + 1;
            }
        }
        return 0;
    }

    private void addRelationalDatabase(Node node, List<Technology> drivers) {
        Set<String> names = drivers.stream().map(Technology::name).collect(Collectors.toCollection(TreeSet::new));
        // A database that was only found in the code of another service isn't shared with that service
        List<Node> databases = nodes.values().stream()
            .filter(other -> other.type == ComponentType.DATABASE && other.source != null).toList();
        boolean isKnown = nodes.values().stream()
            .filter(other -> other.type == ComponentType.DATABASE && isLinked(node, other))
            .anyMatch(database -> new Technology(database.technology, database.type).isRelational()
                // The project's own image doesn't say which product is in it
                || database.source != null && database.technology != null && Technology.ofImage(database.technology).isEmpty());
        if (drivers.isEmpty() || isKnown) {
            return;
        }
        Map<String, List<Node>> declared = databases.stream().filter(database -> names.contains(database.technology))
            .collect(Collectors.groupingBy(database -> database.technology, TreeMap::new, Collectors.toList()));
        if (!declared.isEmpty()) {
            declared.values().forEach(candidates -> link(node, closest(node, candidates), RelationshipType.USES, null, null));
            return;
        }
        List<Technology> servers = drivers.stream().filter(driver -> !driver.isEmbedded()).toList();
        String technology = (servers.isEmpty() ? drivers : servers).stream().map(Technology::name).distinct()
            .collect(Collectors.joining(" or "));
        link(node, shared(node.name + " database", ComponentType.DATABASE, technology), RelationshipType.USES, null, null);
    }

    /** Services and their databases often start the same, such as "account-service" and "account-mongodb". */
    private static Node closest(Node node, List<Node> candidates) {
        Node best = candidates.getFirst();
        for (Node candidate : candidates) {
            int length = commonStart(node.id, candidate.id);
            if (length > MIN_NAME_LENGTH && length > commonStart(node.id, best.id)) {
                best = candidate;
            }
        }
        return best;
    }

    private static int commonStart(String first, String second) {
        int length = 0;
        while (length < Math.min(first.length(), second.length()) && first.charAt(length) == second.charAt(length)) {
            length++;
        }
        return length;
    }

    private Node shared(String name, ComponentType type, String technology) {
        return nodes.computeIfAbsent(key(name), key -> new Node(name, type, technology));
    }

    private boolean isLinked(Node source, Node target) {
        return links.keySet().stream().anyMatch(link -> link.source().equals(source.id) && link.target().equals(target.id));
    }

    private void link(Node source, Node target, RelationshipType type, String description, String technology) {
        if (source != target) {
            links.merge(new Link(source.id, target.id, type), new Detail(description, technology),
                (before, after) -> before.technology() != null ? before : after);
        }
    }

    private void markEntryPoints() {
        Set<String> called = links.keySet().stream().filter(link -> link.type() == RelationshipType.CALLS)
            .map(Link::target).collect(Collectors.toSet());
        List<Node> uncalled = nodes.values().stream().filter(node -> !called.contains(node.id)).toList();
        List<Node> entryPoints = nodes.values().stream().filter(node -> node.isPublic || !called.contains(node.id)
            && (node.hasUserInterface || node.type == ComponentType.API_GATEWAY)).toList();
        if (entryPoints.isEmpty()) {
            Set<String> apis = endpoints.stream().map(ApiEndpoint::componentId).distinct()
                .flatMap(id -> containersOf(id).stream()).map(node -> node.id).collect(Collectors.toSet());
            entryPoints = uncalled.stream().filter(node -> apis.contains(node.id)
                || node.hasCode() && codeNodes().count() == 1).toList();
        }
        entryPoints.forEach(node -> node.isEntryPoint = true);
    }

    /** Adds the libraries that show a connection, for the products that a container is linked to. */
    private void addLibraryTraces() {
        for (Node node : codeNodes().toList()) {
            dependencies(node).filter(Dependency::direct).forEach(dependency -> Technology.ofLibrary(dependency).ifPresent(technology ->
                links.keySet().stream().filter(link -> link.source().equals(node.id)).map(link -> nodes.get(link.target())).distinct()
                    .filter(target -> target.technology != null && List.of(target.technology.split(" or ")).contains(technology.name())
                        || target.name.equals(technology.name()))
                    .forEach(target -> traces.add(new Trace(node.id, target.id, Trace.Kind.LIBRARY,
                        (dependency.groupId().isEmpty() || dependency.groupId().equals(dependency.artifactId()) ? "" : dependency.groupId() + ":") + dependency.artifactId()
                            + (dependency.version() == null ? "" : " " + dependency.version()), null, 0)))));
        }
    }

    private Deployment result() {
        addLibraryTraces();
        return new Deployment(
            nodes.values().stream().map(this::component).sorted(Comparator.comparing(Component::id)).toList(),
            links.entrySet().stream().map(entry -> new Relationship(entry.getKey().source(), entry.getKey().target(),
                    entry.getKey().type(), entry.getValue().description(), entry.getValue().technology()))
                .sorted(Comparator.comparing(Relationship::sourceId).thenComparing(Relationship::targetId)
                    .thenComparing(Relationship::type)).toList(),
            traces.stream().filter(trace -> nodes.containsKey(trace.sourceId()) && nodes.containsKey(trace.targetId())).toList());
    }

    private Component component(Node node) {
        Map<String, String> metadata = new TreeMap<>();
        if (node.source != null) {
            metadata.put(Deployment.SOURCE, node.source);
        }
        if (node.isEntryPoint) {
            metadata.put(Deployment.ENTRY_POINT, "true");
        }
        if (node.directory != null) {
            directories.repositoryOf(node.directory).ifPresent(name -> metadata.put(Deployment.REPOSITORY, name));
        }
        String directory = node.directory == null ? null : root.relativize(node.directory).toString().replace('\\', '/');
        return new Component(node.id, node.name, node.type, node.description, node.technology,
            directory != null && directory.isEmpty() ? "." : directory, metadata);
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            return ""; // Not UTF-8, so it isn't a configuration file
        }
    }

    /** Names differ in their punctuation, for example "Basket.API" and "basket-api". */
    private static String key(String name) {
        Matcher matcher = Pattern.compile("[^a-z0-9]+").matcher(name.toLowerCase(Locale.ROOT));
        return matcher.replaceAll("-").replaceAll("^-|-$", "");
    }
}
