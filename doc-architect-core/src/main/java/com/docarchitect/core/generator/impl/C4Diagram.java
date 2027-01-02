package com.docarchitect.core.generator.impl;

import com.docarchitect.core.model.ArchitectureModel;
import com.docarchitect.core.model.Component;
import com.docarchitect.core.model.ComponentType;
import com.docarchitect.core.model.Deployment;
import com.docarchitect.core.model.MessageFlow;
import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.model.RelationshipType;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * Draws the first three levels of the C4 model: the system and its surroundings, what runs inside it, and the parts of
 * each service.
 *
 * <p>The diagrams are flowcharts in the colours of C4, because Mermaid's own C4 diagrams place everything in a grid and
 * draw arrows across the boxes.</p>
 */
final class C4Diagram {

    private static final String STYLES = """
          classDef person fill:#08427b,color:#fff,stroke:#052e56
          classDef system fill:#1168bd,color:#fff,stroke:#0b4884
          classDef container fill:#438dd5,color:#fff,stroke:#2e6295
          classDef component fill:#85bbf0,color:#000,stroke:#5d82a8
          classDef store fill:#2f6fb0,color:#fff,stroke:#1f4f80
          classDef queue fill:#b5651d,color:#fff,stroke:#7d4512
          classDef external fill:#8a8a8a,color:#fff,stroke:#6b6b6b
        """;
    private static final String USER = "user([\"<b>User</b>\"]):::person";
    private static final int MAX_PARTS = 40;
    private static final int MAX_GROUPS = 24;
    private static final int MAX_GROUP_ARROWS = 40;
    /** With more external systems than this, those of the same service share one arrow. */
    private static final int MAX_SINGLE_EXTERNAL_SYSTEMS = 8;
    private static final int EXTERNAL_SYSTEMS_PER_COLUMN = 5;
    private static final Map<ComponentType, String> COUNTED = new LinkedHashMap<>();

    static {
        COUNTED.put(ComponentType.SERVICE, "service");
        COUNTED.put(ComponentType.API_GATEWAY, "gateway");
        COUNTED.put(ComponentType.DATABASE, "database");
        COUNTED.put(ComponentType.CACHE, "cache");
        COUNTED.put(ComponentType.MESSAGE_BROKER, "message broker");
    }

    private final ArchitectureModel model;
    private final Deployment deployment;
    private final Map<String, String> externalCallers;
    private final Map<String, Component> containers;

    private C4Diagram(ArchitectureModel model, FlowSettings settings) {
        this.model = model;
        this.deployment = model.deployment().isEmpty() ? fromComponents(model) : model.deployment();
        this.containers = deployment.containers().stream()
            .collect(Collectors.toMap(Component::id, c -> c, (first, second) -> first, LinkedHashMap::new));
        this.externalCallers = externalCallers(settings);
    }

    /** Draws the system as one box, with the people and systems around it. */
    static String context(ArchitectureModel model, FlowSettings settings) {
        return new C4Diagram(model, settings).context();
    }

    /** Draws everything that runs. */
    static String containers(ArchitectureModel model, FlowSettings settings) {
        return new C4Diagram(model, settings).containers();
    }

    /** Draws the parts of each service. */
    static String components(ArchitectureModel model, FlowSettings settings) {
        return new C4Diagram(model, settings).components();
    }

    /** Models without a deployment come from older versions or other programs. */
    private static Deployment fromComponents(ArchitectureModel model) {
        List<Component> projects = model.components().stream().filter(component -> !isClass(component)).toList();
        List<Component> parts = projects.isEmpty() ? model.components() : projects;
        List<Component> services = parts.stream()
            .filter(component -> component.type() != ComponentType.LIBRARY && component.type() != ComponentType.MODULE).toList();
        List<Component> shown = services.isEmpty() ? parts : services;
        Set<String> ids = shown.stream().map(Component::id).collect(Collectors.toSet());
        return new Deployment(shown, model.relationships().stream()
            .filter(relationship -> relationship.type() != RelationshipType.IMPORTS)
            .filter(relationship -> ids.contains(relationship.sourceId()) && ids.contains(relationship.targetId())).toList());
    }

    /** Returns the systems that send events to this one, such as payment providers, with the service that gets them. */
    private Map<String, String> externalCallers(FlowSettings settings) {
        Map<String, String> callers = new TreeMap<>();
        for (MessageFlow flow : settings.select(model.messageFlows())) {
            if (RestFlows.isRestEvent(flow)) {
                String receiver = containers.containsKey(flow.subscriberComponentId()) ? flow.subscriberComponentId()
                    : flow.subscribedIn() == null ? null : containerOf(Path.of(flow.subscribedIn().file()));
                if (receiver != null) {
                    callers.putIfAbsent(settings.callerName(flow), receiver);
                }
            }
        }
        return callers;
    }

    /** Returns the container whose directory is closest above a path. */
    private String containerOf(Path path) {
        return deployment.containers().stream().filter(container -> container.repository() != null)
            .filter(container -> container.repository().equals(".") || path.startsWith(container.repository()))
            .max(Comparator.comparingInt((Component container) ->
                container.repository().equals(".") ? 0 : Path.of(container.repository()).getNameCount())
                .thenComparing(Component::id, Comparator.reverseOrder()))
            .map(Component::id).orElse(null);
    }

    private String context() {
        StringBuilder sb = start("# C4 Context Diagram");
        if (containers.isEmpty()) {
            return placeholder(sb);
        }
        boolean hasUser = deployment.containers().stream().anyMatch(C4Diagram::isEntryPoint);
        if (hasUser) {
            line(sb, USER);
        }
        line(sb, "system[\"" + label(model.projectName(), "Software system", null) + "<br/>" + summary() + "\"]:::system");
        if (hasUser) {
            line(sb, "user -->|Uses| system");
        }
        externalCallers.keySet().forEach(caller -> {
            appendExternalCaller(sb, caller);
            line(sb, externalId(caller) + " -->|HTTP| system");
        });
        List<Component> externals =
            deployment.containers().stream().filter(container -> container.type() == ComponentType.EXTERNAL).toList();
        Map<String, String> incoming = new TreeMap<>();
        deployment.relationships().forEach(relationship -> incoming.merge(relationship.sourceId(),
            relationship.description() == null ? "HTTP" : relationship.description(), (first, second) -> first.contains(second) ? first : first + ", " + second));
        if (externals.size() > MAX_SINGLE_EXTERNAL_SYSTEMS) {
            List<Component> callers = externals.stream().filter(external -> incoming.containsKey(external.id())).toList();
            List<Component> others = externals.stream().filter(external -> !incoming.containsKey(external.id())).toList();
            if (!callers.isEmpty()) {
                appendExternalSystems(sb, "callers", "External systems that also call this one", callers);
                line(sb, "callers <-->|Webhooks and sign-in| system");
            }
            if (!others.isEmpty()) {
                appendExternalSystems(sb, "systems", "External systems", others);
                line(sb, "system -->|Uses| systems");
            }
            return end(sb);
        }
        externals.forEach(external -> {
            appendContainer(sb, external);
            if (incoming.containsKey(external.id())) {
                line(sb, id(external.id()) + " -->" + arrowLabel(incoming.get(external.id())) + " system");
            }
            boolean isUsed = deployment.relationships().stream().anyMatch(relationship -> relationship.targetId().equals(external.id()));
            if (!isUsed && incoming.containsKey(external.id())) {
                return;
            }
            boolean isCalled = deployment.relationships().stream().anyMatch(relationship ->
                relationship.targetId().equals(external.id()) && relationship.type() == RelationshipType.CALLS);
            line(sb, "system -->|" + (isCalled ? "HTTP" : "Uses") + "| " + id(external.id()));
        });
        return end(sb);
    }

    private String summary() {
        return COUNTED.entrySet().stream().map(entry -> {
            long count = deployment.containers().stream().filter(container -> container.type() == entry.getKey()).count();
            return count == 0 ? "" : count + " " + entry.getValue() + (count == 1 ? "" : "s");
        }).filter(text -> !text.isEmpty()).collect(Collectors.joining(", "));
    }

    private String containers() {
        StringBuilder sb = start("# C4 Container Diagram");
        if (containers.isEmpty()) {
            return placeholder(sb);
        }
        if (deployment.containers().stream().anyMatch(C4Diagram::isEntryPoint)) {
            line(sb, USER);
        }
        line(sb, "subgraph system[\"" + MermaidGenerator.escape(model.projectName()) + "\"]");
        Map<String, List<Component>> repositories = repositories();
        repositories.forEach((repository, services) -> {
            line(sb, "subgraph " + id("repo_" + repository) + "[\"" + MermaidGenerator.escape(repository) + " (repository)\"]");
            services.forEach(service -> appendContainer(sb, service));
            line(sb, "end");
        });
        deployment.containers().stream().filter(container -> container.type() != ComponentType.EXTERNAL)
            .filter(container -> repositoryOf(container) == null).forEach(container -> appendContainer(sb, container));
        line(sb, "end");
        Map<String, List<Component>> grouped = externalSystemsByUser();
        Set<String> inGroups = grouped.values().stream().flatMap(List::stream).map(Component::id).collect(Collectors.toSet());
        deployment.containers().stream().filter(container -> container.type() == ComponentType.EXTERNAL)
            .filter(container -> !inGroups.contains(container.id())).forEach(container -> appendContainer(sb, container));
        grouped.forEach((user, systems) ->
            appendExternalSystems(sb, "systems_" + id(user), "External systems of " + containers.get(user).name(), systems));
        externalCallers.keySet().forEach(caller -> appendExternalCaller(sb, caller));

        deployment.containers().stream().filter(C4Diagram::isEntryPoint)
            .forEach(container -> line(sb, "user --> " + id(container.id())));
        externalCallers.forEach((caller, receiver) -> line(sb, externalId(caller) + " -->|HTTP| " + id(receiver)));
        deployment.relationships().stream()
            .filter(relationship -> containers.containsKey(relationship.sourceId()) && containers.containsKey(relationship.targetId()))
            .filter(relationship -> !inGroups.contains(relationship.targetId()))
            .limit(DependencyDiagram.MAX_EDGES).forEach(relationship -> appendRelationship(sb, relationship));
        grouped.keySet().forEach(user -> line(sb, id(user) + " --> systems_" + id(user)));
        line(sb, "style system fill:none,stroke:#888,stroke-dasharray:5 5");
        repositories.keySet().forEach(repository -> line(sb, "style " + id("repo_" + repository) + " fill:none,stroke:#888"));
        return end(sb) + (containers.values().stream().anyMatch(container -> container.type() == ComponentType.MESSAGE_BROKER)
            ? "\nDashed arrows are messages.\n" : "") + repositoryDiagram(repositories);
    }

    private static String repositoryOf(Component container) {
        return container.metadata() == null ? null : container.metadata().get(Deployment.REPOSITORY);
    }

    private Map<String, List<Component>> repositories() {
        return deployment.containers().stream().filter(container -> repositoryOf(container) != null)
            .collect(Collectors.groupingBy(C4Diagram::repositoryOf, TreeMap::new, Collectors.toList()));
    }

    /**
     * Draws which repositories need each other: because a service calls a service in another repository, or because both use
     * the same database or broker.
     */
    private String repositoryDiagram(Map<String, List<Component>> repositories) {
        if (repositories.size() < 2) {
            return "";
        }
        Map<String, Set<String>> users = new TreeMap<>();
        Map<String, Set<String>> calls = new TreeMap<>();
        deployment.relationships().stream()
            .filter(relationship -> containers.containsKey(relationship.sourceId()) && containers.containsKey(relationship.targetId()))
            .forEach(relationship -> {
                String source = repositoryOf(containers.get(relationship.sourceId()));
                Component target = containers.get(relationship.targetId());
                String targetRepository = repositoryOf(target);
                if (source != null && targetRepository != null && !source.equals(targetRepository)) {
                    calls.computeIfAbsent(source, key -> new TreeSet<>()).add(targetRepository);
                } else if (source != null && targetRepository == null && target.type() != ComponentType.EXTERNAL) {
                    users.computeIfAbsent(target.id(), key -> new TreeSet<>()).add(source);
                }
            });
        users.values().removeIf(sources -> sources.size() < 2);
        StringBuilder sb = new StringBuilder("\n## Repositories\n\nAn arrow means that a service calls a service in the other "
            + "repository. Databases and other servers are only shown if several repositories use them.\n\n```mermaid\nflowchart LR\n");
        repositories.forEach((repository, services) -> line(sb, id("repo_" + repository) + "[\"" + label(repository,
            services.size() + (services.size() == 1 ? " service" : " services"), null) + "\"]:::system"));
        users.keySet().forEach(target -> appendContainer(sb, containers.get(target)));
        calls.forEach((source, targets) ->
            targets.forEach(target -> line(sb, id("repo_" + source) + " --> " + id("repo_" + target))));
        users.forEach((target, sources) -> sources.forEach(source -> line(sb, id("repo_" + source) + " --> " + id(target))));
        return end(sb);
    }

    /** Finds services with many external systems that no other service uses. Single arrows would make the diagram very wide. */
    private Map<String, List<Component>> externalSystemsByUser() {
        Map<String, Set<String>> users = new TreeMap<>();
        deployment.relationships().forEach(relationship ->
            users.computeIfAbsent(relationship.targetId(), key -> new TreeSet<>()).add(relationship.sourceId()));
        Map<String, List<Component>> systems = deployment.containers().stream()
            .filter(container -> container.type() == ComponentType.EXTERNAL && users.getOrDefault(container.id(), Set.of()).size() == 1)
            .collect(Collectors.groupingBy(container -> users.get(container.id()).iterator().next(), TreeMap::new, Collectors.toList()));
        systems.entrySet().removeIf(entry ->
            entry.getValue().size() <= MAX_SINGLE_EXTERNAL_SYSTEMS || !containers.containsKey(entry.getKey()));
        return systems;
    }

    /** Draws external systems in a block. Invisible links put them below each other. */
    private static void appendExternalSystems(StringBuilder sb, String id, String title, List<Component> systems) {
        line(sb, "subgraph " + id + "[\"" + MermaidGenerator.escape(title) + "\"]");
        systems.forEach(system -> appendContainer(sb, system));
        for (int i = 1; i < systems.size(); i++) {
            if (i % EXTERNAL_SYSTEMS_PER_COLUMN != 0) {
                line(sb, id(systems.get(i - 1).id()) + " ~~~ " + id(systems.get(i).id()));
            }
        }
        line(sb, "end");
        line(sb, "style " + id + " fill:none,stroke:#888");
    }

    private static void appendRelationship(StringBuilder sb, Relationship relationship) {
        String source = id(relationship.sourceId());
        String target = id(relationship.targetId());
        switch (relationship.type()) {
            case PUBLISHES -> line(sb, source + " -.->" + arrowLabel(relationship.description()) + " " + target);
            case SUBSCRIBES -> line(sb, target + " -.->" + arrowLabel(relationship.description()) + " " + source);
            case CALLS -> line(sb, source + " -->" + arrowLabel(relationship.description() != null ? relationship.description() : relationship.technology()) + " " + target);
            default -> line(sb, source + " --> " + target);
        }
    }

    private String components() {
        StringBuilder sb = new StringBuilder("# C4 Component Diagram\n\n");
        if (containers.isEmpty()) {
            return placeholder(sb.append("```mermaid\nflowchart TB\n"));
        }
        Set<String> directories = deployment.containers().stream().map(Component::repository)
            .filter(directory -> directory != null).collect(Collectors.toSet());
        Map<String, List<Component>> parts = new LinkedHashMap<>();
        model.components().stream().filter(component -> component.repository() != null)
            .filter(component -> isClass(component) || !directories.contains(component.repository()))
            .sorted(Comparator.comparing(Component::name)).forEach(component -> {
                String container = containerOf(Path.of(component.repository()));
                if (container != null && (isClass(component) || !containers.get(container).repository().equals("."))) {
                    parts.computeIfAbsent(container, key -> new ArrayList<>()).add(component);
                }
            });
        deployment.containers().stream().filter(container -> container.repository() != null)
            .forEach(container -> libraries(container).stream().filter(library -> !directories.contains(library.repository()))
                .forEach(library -> {
                    List<Component> known = parts.computeIfAbsent(container.id(), key -> new ArrayList<>());
                    if (!known.contains(library)) {
                        known.add(library);
                    }
                }));
        if (parts.isEmpty()) {
            return sb.append("No parts inside the services were found. The [container diagram](../overview/container-diagram.md) "
                + "shows the services.\n").toString();
        }
        sb.append("The parts of each service, and the modules of this project that it uses.\n\n");
        containers.values().stream().filter(container -> parts.containsKey(container.id()))
            .forEach(container -> appendParts(sb, container, parts.get(container.id())));
        return sb.toString();
    }

    /** Returns the modules in this project that a container uses, also through other modules. */
    private Set<Component> libraries(Component container) {
        Map<String, Component> byId = model.components().stream()
            .collect(Collectors.toMap(Component::id, c -> c, (first, second) -> first));
        List<String> open = new ArrayList<>(model.components().stream()
            .filter(component -> !isClass(component) && container.repository().equals(component.repository()))
            .map(Component::id).toList());
        Set<String> seen = new LinkedHashSet<>(open);
        Set<Component> libraries = new LinkedHashSet<>();
        while (!open.isEmpty()) {
            String source = open.removeFirst();
            model.relationships().stream().filter(relationship -> relationship.type() == RelationshipType.DEPENDS_ON)
                .filter(relationship -> relationship.sourceId().equals(source) && byId.containsKey(relationship.targetId()))
                .filter(relationship -> seen.add(relationship.targetId())).forEach(relationship -> {
                    libraries.add(byId.get(relationship.targetId()));
                    open.add(relationship.targetId());
                });
        }
        return libraries;
    }

    private void appendParts(StringBuilder sb, Component container, List<Component> parts) {
        if (parts.size() > MAX_PARTS) {
            Map<String, List<Component>> groups = PartGroups.byDirectory(parts, MAX_GROUPS);
            if (groups.size() > 1) {
                appendGroups(sb, container, parts.size(), groups);
                return;
            }
        }
        List<Component> shown = parts.stream()
            .sorted(Comparator.comparing(Component::name)).limit(MAX_PARTS).toList();
        sb.append("## ").append(container.name()).append("\n\n```mermaid\nflowchart TB\n");
        line(sb, "subgraph container[\"" + MermaidGenerator.escape(container.name()) + "\"]");
        Map<String, String> ids = new LinkedHashMap<>();
        model.components().stream().filter(component -> container.repository().equals(component.repository()) && !isClass(component))
            .findFirst().ifPresent(own -> ids.put(own.id(), "own"));
        if (!ids.isEmpty() && shown.stream().anyMatch(part -> !isClass(part))) {
            line(sb, "own[\"" + label(container.name(), "Service", container.technology()) + "\"]:::container");
        }
        for (Component part : shown) {
            ids.put(part.id(), "c" + ids.size());
            line(sb, ids.get(part.id()) + "[\"" + label(part.name(), "Component", part.technology()) + "\"]:::component");
        }
        line(sb, "end");
        Map<String, Long> arrows = model.relationships().stream()
            .filter(relationship -> relationship.type() != RelationshipType.IMPORTS)
            .filter(relationship -> ids.containsKey(relationship.sourceId()) && ids.containsKey(relationship.targetId()))
            .filter(relationship -> !relationship.sourceId().equals(relationship.targetId()))
            .collect(Collectors.groupingBy(relationship -> ids.get(relationship.sourceId()) + " --> "
                + ids.get(relationship.targetId()), LinkedHashMap::new, Collectors.counting()));
        boolean hasCircles = appendArrows(sb, arrows.keySet().stream().limit(DependencyDiagram.MAX_EDGES).toList(), arrows);
        line(sb, "style container fill:none,stroke:#888,stroke-dasharray:5 5");
        sb.append(STYLES).append("```\n\n");
        if (hasCircles) {
            sb.append("Red arrows connect parts that use each other, with the number of connections in each direction.\n\n");
        }
        if (shown.size() < parts.size()) {
            sb.append("The diagram shows ").append(shown.size()).append(" of ").append(parts.size())
                .append(" parts. The component catalog has all of them.\n\n");
        }
    }

    /** Draws the directories of a large service, and the dependencies between them. */
    private void appendGroups(StringBuilder sb, Component container, int partCount, Map<String, List<Component>> groups) {
        sb.append("## ").append(container.name()).append("\n\n```mermaid\nflowchart TB\n");
        line(sb, "subgraph container[\"" + MermaidGenerator.escape(container.name()) + "\"]");
        String prefix = commonDirectory(groups.keySet());
        Map<String, String> ids = new HashMap<>();
        int number = 0;
        for (Map.Entry<String, List<Component>> group : groups.entrySet()) {
            String id = "g" + number++;
            group.getValue().forEach(part -> ids.put(part.id(), id));
            String name = group.getKey().length() <= prefix.length() ? "Other parts" : group.getKey().substring(prefix.length());
            boolean hasOwnGroups = groups.keySet().stream().anyMatch(other -> other.startsWith(group.getKey() + "/"));
            String count = group.getValue().size() + (group.getValue().size() == 1 ? " part" : " parts");
            line(sb, id + "[\"" + label(hasOwnGroups && !name.equals("Other parts") ? name + " (other)" : name, null, count)
                + "\"]:::component");
        }
        line(sb, "end");
        Map<String, Long> arrows = model.relationships().stream()
            .filter(relationship -> relationship.type() != RelationshipType.IMPORTS)
            .filter(relationship -> ids.containsKey(relationship.sourceId()) && ids.containsKey(relationship.targetId()))
            .filter(relationship -> !ids.get(relationship.sourceId()).equals(ids.get(relationship.targetId())))
            .collect(Collectors.groupingBy(relationship ->
                ids.get(relationship.sourceId()) + " --> " + ids.get(relationship.targetId()), TreeMap::new, Collectors.counting()));
        List<String> shown = arrows.entrySet().stream()
            .sorted(Map.Entry.<String, Long>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
            .limit(MAX_GROUP_ARROWS).map(Map.Entry::getKey).toList();
        boolean hasCircles = appendArrows(sb, shown, arrows);
        line(sb, "style container fill:none,stroke:#888,stroke-dasharray:5 5");
        sb.append(STYLES).append("```\n\n");
        sb.append("The ").append(partCount).append(" parts are grouped by directory");
        sb.append(prefix.isEmpty() ? "" : " in `" + prefix.substring(0, prefix.length() - 1) + "`").append(". ");
        if (arrows.size() > MAX_GROUP_ARROWS) {
            sb.append("The diagram shows the ").append(MAX_GROUP_ARROWS).append(" strongest of ").append(arrows.size())
                .append(" connections. ");
        }
        sb.append("The component catalog has all parts.\n\n");
        if (hasCircles) {
            sb.append("Red arrows connect directories that use each other, with the number of connections in each direction. "
                + "[Package dependencies](../dependencies/package-dependencies.md) lists the files.\n\n");
        }
    }

    /**
     * Draws arrows such as "a --> b". Two parts that use each other get a single red arrow with two heads.
     *
     * @param shown arrows to draw
     * @param all all arrows with the number of connections, because the way back can be too weak to be shown
     * @return whether there are red arrows
     */
    private static boolean appendArrows(StringBuilder sb, List<String> shown, Map<String, Long> all) {
        Set<String> drawn = new LinkedHashSet<>();
        List<Integer> red = new ArrayList<>();
        for (String arrow : shown) {
            String[] ends = arrow.split(" --> ");
            String back = ends[1] + " --> " + ends[0];
            if (drawn.contains(back)) {
                continue;
            }
            if (all.containsKey(back)) {
                red.add(drawn.size());
                line(sb, ends[0] + " <==>|" + all.get(arrow) + " / " + all.get(back) + "| " + ends[1]);
            } else {
                line(sb, arrow);
            }
            drawn.add(arrow);
        }
        sb.append(PackageDiagram.circularStyle(red));
        return !red.isEmpty();
    }

    /** Returns the directory that all groups are in, with a slash at the end, or an empty text. */
    private static String commonDirectory(Set<String> directories) {
        String common = directories.iterator().next() + "/";
        for (String directory : directories) {
            while (!(directory + "/").startsWith(common)) {
                common = common.substring(0, common.lastIndexOf('/', common.length() - 2) + 1);
            }
        }
        return common;
    }

    // ==================== Elements ====================

    private static void appendContainer(StringBuilder sb, Component container) {
        String id = id(container.id());
        String technology = container.technology() == null ? container.description() : container.technology();
        line(sb, switch (container.type()) {
            case DATABASE -> id + "[(\"" + label(container.name(), null, technology) + "\")]:::store";
            case CACHE -> id + "[(\"" + label(container.name(), null, technology) + "\")]:::store";
            case MESSAGE_BROKER -> id + "{{\"" + label(container.name(), null, technology) + "\"}}:::queue";
            case EXTERNAL -> id + "[\"" + label(container.name(), "External system", technology) + "\"]:::external";
            default -> id + "[\"" + label(container.name(), "Container", technology) + "\"]:::container";
        });
    }

    private static void appendExternalCaller(StringBuilder sb, String caller) {
        line(sb, externalId(caller) + "[\"" + label(caller, "External system", null) + "\"]:::external");
    }

    private static String label(String name, String kind, String detail) {
        boolean hasDetail = detail != null && !detail.isBlank() && !detail.equals(name);
        String second = kind == null ? (hasDetail ? text(detail) : "") : hasDetail ? kind + ": " + text(detail) : kind;
        return "<b>" + text(name) + "</b>" + (second.isEmpty() ? "" : "<br/>" + second);
    }

    private static String text(String text) {
        return MermaidGenerator.escape(text).replace("<", "&lt;").replace(">", "&gt;");
    }

    private static String arrowLabel(String text) {
        return text == null || text.isBlank() ? "" : "|" + text(text).replace("|", "/") + "|";
    }

    /** The prefix keeps the ID apart from Mermaid's keywords. */
    private static String id(String containerId) {
        return "c_" + MermaidGenerator.sanitizeId(containerId);
    }

    private static String externalId(String caller) {
        return "external_" + MermaidGenerator.sanitizeId(caller);
    }

    private static boolean isEntryPoint(Component container) {
        return "true".equals(container.metadata().get(Deployment.ENTRY_POINT));
    }

    private static boolean isClass(Component component) {
        return component.metadata().containsKey("fullyQualifiedName") || component.metadata().containsKey("appName");
    }

    private static StringBuilder start(String title) {
        return new StringBuilder(title).append("\n\n```mermaid\nflowchart TB\n");
    }

    private static String placeholder(StringBuilder sb) {
        return sb.append("  A[No components found]\n```\n").toString();
    }

    private static String end(StringBuilder sb) {
        return sb.append(STYLES).append("```\n").toString();
    }

    private static void line(StringBuilder sb, String text) {
        sb.append("  ").append(text).append('\n');
    }
}
