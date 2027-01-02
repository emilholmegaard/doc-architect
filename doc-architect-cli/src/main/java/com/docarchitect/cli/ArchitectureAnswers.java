package com.docarchitect.cli;

import com.docarchitect.core.model.ApiEndpoint;
import com.docarchitect.core.model.ArchitectureModel;
import com.docarchitect.core.model.Component;
import com.docarchitect.core.model.ComponentType;
import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.model.Dependency;
import com.docarchitect.core.model.MessageFlow;
import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.util.EventMap;
import com.docarchitect.core.util.BlindSpots;

import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Answers questions about a model with short Markdown texts for AI assistants.
 *
 * <p>Large models would fill the context of an assistant, so every list has a limit and says how
 * many elements were left out.
 */
final class ArchitectureAnswers {

    /** Elements in a list if the caller doesn't choose a limit. */
    static final int DEFAULT_LIMIT = 50;

    private static final char PACKAGE_SEPARATOR = ':';
    private static final int TOP_LIBRARIES = 15;
    private static final int MAX_FIELDS = 30;

    private final ArchitectureModel model;
    private final Map<String, String> names;

    ArchitectureAnswers(ArchitectureModel model) {
        this.model = model;
        this.names = model.components().stream()
            .collect(Collectors.toMap(Component::id, Component::name, (first, second) -> first));
    }

    /** Describes the components and how they depend on each other. */
    String overview() {
        StringBuilder sb = new StringBuilder("# ").append(model.projectName()).append("\n\n")
            .append(model.components().size()).append(" components, ")
            .append(model.relationships().size()).append(" internal relationships, ")
            .append(model.dependencies().size()).append(" external dependencies, ")
            .append(model.apiEndpoints().size()).append(" API endpoints, ")
            .append(model.dataEntities().size()).append(" data entities, ")
            .append(model.messageFlows().size()).append(" message flows.\n");
        if (model.qualityReport() != null) {
            section(sb, "What this result doesn't show", BlindSpots.messages(model.qualityReport().gaps()), DEFAULT_LIMIT);
        }

        if (model.components().isEmpty() && model.apiEndpoints().isEmpty() && model.dataEntities().isEmpty()) {
            return sb.append("\nNothing was found. Check that the server runs in the project directory, "
                + "and that the project uses a supported technology.\n").toString();
        }

        section(sb, "What runs", model.deployment().containers().stream().map(ArchitectureAnswers::describe).toList(), DEFAULT_LIMIT);
        section(sb, "How it is connected", connections(), DEFAULT_LIMIT);

        Map<ComponentType, List<Component>> byType = model.components().stream()
            .collect(Collectors.groupingBy(Component::type, TreeMap::new, Collectors.toList()));
        byType.forEach((type, components) -> section(sb, "Components: " + type.name().toLowerCase(Locale.ROOT),
            components.stream().map(ArchitectureAnswers::describe).sorted().toList(), DEFAULT_LIMIT));

        section(sb, "Dependencies between components", targets(id -> !isPackage(id)), DEFAULT_LIMIT);
        section(sb, "Dependencies between packages", targets(ArchitectureAnswers::isPackage), DEFAULT_LIMIT);

        Map<String, Set<String>> users = new TreeMap<>();
        for (Dependency dependency : model.dependencies()) {
            users.computeIfAbsent(library(dependency), key -> new TreeSet<>()).add(dependency.sourceComponentId());
        }
        section(sb, "Most used libraries", users.entrySet().stream()
            .sorted(Comparator.comparing((Map.Entry<String, Set<String>> entry) -> -entry.getValue().size()))
            .map(entry -> entry.getKey() + " (used by " + entry.getValue().size() + ")").toList(), TOP_LIBRARIES);
        return sb.toString();
    }

    private List<String> connections() {
        Map<String, String> containers = model.deployment().containers().stream()
            .collect(Collectors.toMap(Component::id, Component::name, (first, second) -> first));
        return model.deployment().relationships().stream().map(relationship -> {
            String label = relationship.description() != null ? relationship.description() : relationship.technology();
            return containers.getOrDefault(relationship.sourceId(), relationship.sourceId()) + " "
                + relationship.type().name().toLowerCase(Locale.ROOT).replace('_', ' ') + " "
                + containers.getOrDefault(relationship.targetId(), relationship.targetId())
                + (label == null ? "" : " (" + label + ")");
        }).toList();
    }

    private List<String> targets(Predicate<String> sources) {
        Map<String, Set<String>> targets = new TreeMap<>();
        for (Relationship relationship : model.relationships()) {
            String source = relationship.sourceId();
            if (sources.test(source) && !source.equals(relationship.targetId())) {
                String target = name(relationship.targetId());
                // The component is only repeated for packages of other components
                String prefix = source.substring(0, source.indexOf(PACKAGE_SEPARATOR) + 1);
                targets.computeIfAbsent(name(source), key -> new TreeSet<>())
                    .add(!prefix.isEmpty() && target.startsWith(prefix) ? target.substring(prefix.length()) : target);
            }
        }
        return targets.entrySet().stream()
            .map(entry -> entry.getKey() + " → " + String.join(", ", entry.getValue())).toList();
    }

    /** Shows what a component or package uses and what uses it, or which components use a library. */
    String dependencies(String search) {
        // Packages and classes are only known from the relationships
        Map<String, String> elements = new TreeMap<>();
        model.relationships().forEach(r -> Stream.of(r.sourceId(), r.targetId()).forEach(id -> elements.put(id, name(id))));
        model.components().forEach(component -> elements.put(component.id(), describe(component)));

        List<String> matches = elements.keySet().stream().filter(id -> isNamed(id, search)).toList();
        boolean exact = !matches.isEmpty();
        if (!exact) {
            matches = elements.keySet().stream().filter(id -> contains(name(id), search)).toList();
        }
        List<Dependency> libraries = model.dependencies().stream()
            .filter(dependency -> contains(library(dependency), search)).toList();
        if (matches.isEmpty() && libraries.isEmpty() && traces(search).isEmpty()) {
            return "No component, package or library matches \"" + search + "\". The scan may also have missed it.\n";
        }

        StringBuilder sb = new StringBuilder();
        if (matches.size() > 1 && !exact) {
            section(sb, "Several elements match \"" + search + "\". Ask again with one name",
                matches.stream().map(elements::get).sorted().toList(), DEFAULT_LIMIT);
            matches = List.of();
        }
        for (String id : matches) {
            sb.append("\n# ").append(elements.get(id)).append('\n');
            section(sb, "Uses", distinct(model.relationships().stream()
                .filter(r -> r.sourceId().equals(id) && !r.targetId().equals(id))
                .map(r -> name(r.targetId()) + kind(r)).toList()), DEFAULT_LIMIT);
            section(sb, "Used by", distinct(model.relationships().stream()
                .filter(r -> r.targetId().equals(id) && !r.sourceId().equals(id))
                .map(r -> name(r.sourceId()) + kind(r)).toList()), DEFAULT_LIMIT);
            section(sb, "Libraries", distinct(model.dependencies().stream()
                .filter(d -> d.sourceComponentId().equals(id))
                .map(d -> library(d) + version(d)).toList()), DEFAULT_LIMIT);
        }
        libraryUsers(sb, search, libraries);
        section(sb, "Where it is declared and imported", libraryUses(search), DEFAULT_LIMIT);
        section(sb, "Evidence for connections", traces(search), DEFAULT_LIMIT);
        return sb.toString().strip() + "\n";
    }

    private List<String> libraryUses(String search) {
        return model.libraryUses().stream().filter(use -> contains(use.library(), search)).map(use -> use.library()
            + (use.version() == null ? "" : " " + use.version()) + " in " + name(use.componentId())
            + (use.declaredIn() == null ? "" : ", declared in " + use.declaredIn() + ":" + use.line())
            + (use.files() == 0 ? ", no import found" : ", imported by " + use.files() + (use.files() == 1 ? " file: " : " files: ")
                + String.join(", ", use.examples()))).sorted().toList();
    }

    /** Shows the settings, code and endpoints that connect a container with others. */
    private List<String> traces(String search) {
        Map<String, String> containers = model.deployment().containers().stream()
            .collect(Collectors.toMap(Component::id, Component::name, (first, second) -> first));
        return model.deployment().traces().stream().map(trace -> containers.getOrDefault(trace.sourceId(), trace.sourceId()) + " → "
                + containers.getOrDefault(trace.targetId(), trace.targetId()) + ": " + trace.kind().name().toLowerCase(Locale.ROOT).replace('_', ' ')
                + " " + trace.text() + (trace.file() == null ? "" : " in " + trace.file() + (trace.line() > 0 ? ":" + trace.line() : "")))
            .filter(line -> contains(line, search)).sorted().toList();
    }

    /**
     * Lists everything with a text in its name, for a search in several systems.
     *
     * @param search part of a name
     * @param limit most elements of each kind
     * @return Markdown list; empty if nothing matches
     */
    String mentions(String search, int limit) {
        StringBuilder sb = new StringBuilder();
        mentions(sb, "Runs or external system", model.deployment().containers().stream()
            .filter(container -> contains(container.name() + " " + container.technology(), search)).map(container -> describe(container)
                + (container.type() == ComponentType.EXTERNAL ? ", external" : "")).toList(), limit);
        mentions(sb, "Library", libraryUses(search), limit);
        if (model.libraryUses().isEmpty()) {
            mentions(sb, "Library", distinct(model.dependencies().stream().filter(d -> contains(library(d), search))
                .map(d -> library(d) + version(d) + " in " + name(d.sourceComponentId())).toList()), limit);
        }
        mentions(sb, "Table or collection", model.dataEntities().stream().filter(entity -> contains(entity.name(), search))
            .map(entity -> entity.name() + " in " + name(entity.componentId())).toList(), limit);
        mentions(sb, "Endpoint", model.apiEndpoints().stream().filter(endpoint -> contains(endpoint.path(), search))
            .map(endpoint -> endpoint.method() + " " + endpoint.path()).toList(), limit);
        return sb.toString();
    }

    private static void mentions(StringBuilder sb, String kind, List<String> lines, int limit) {
        lines.stream().limit(limit).forEach(line -> sb.append("- ").append(kind).append(": ").append(line).append('\n'));
        if (lines.size() > limit) {
            sb.append("- … and ").append(lines.size() - limit).append(" more of this kind\n");
        }
    }

    private void libraryUsers(StringBuilder sb, String search, List<Dependency> libraries) {
        section(sb, "Components that use a library with \"" + search + "\" in its name", distinct(libraries.stream()
            .map(d -> name(d.sourceComponentId()) + " uses " + library(d) + version(d)).toList()), DEFAULT_LIMIT);
    }

    /** Lists API endpoints. */
    String endpoints(String filter, int limit) {
        return list("API endpoints", model.apiEndpoints(), this::describe, filter, limit);
    }

    /** Lists data entities with their fields. */
    String entities(String filter, int limit) {
        return list("Data entities", model.dataEntities(), this::describe, filter, limit);
    }

    /** Lists events with the services that send and receive them. */
    String messageFlows(String filter, int limit) {
        EventMap events = EventMap.create(model.messageFlows(), model.components());
        List<MessageFlow> requests = model.messageFlows().stream()
            .filter(flow -> !EventMap.isAsynchronous(flow)).toList();
        if (events.events().isEmpty()) {
            return list("Message flows", requests, this::describe, filter, limit);
        }
        String answer = list("Events", events.events(), ArchitectureAnswers::describe, filter, limit);
        return requests.isEmpty() ? answer
            : answer + "\n" + list("REST events and resources", requests, this::describe, filter, limit);
    }

    private static String describe(EventMap.Event event) {
        StringBuilder sb = new StringBuilder(event.name()).append(" (").append(event.broker()).append(")");
        append(sb, ", message: ", String.join(", ", event.messageTypes().stream().limit(MAX_FIELDS).toList()));
        append(sb, ", sent by: ", participants(event.senders()));
        append(sb, ", received by: ", participants(event.receivers()));
        return sb.append(switch (event.status()) {
            case MATCHED -> "";
            case NO_RECEIVER -> ", NO RECEIVER FOUND";
            case NO_SENDER -> ", NO SENDER FOUND";
            case UNKNOWN_NAME -> ", name only known at runtime";
        }).toString();
    }

    private static String participants(List<EventMap.Participant> participants) {
        return participants.stream().map(participant -> participant.files().isEmpty() ? participant.service()
                : participant.service() + " [" + String.join(", ", participant.files()) + "]")
            .collect(Collectors.joining("; "));
    }

    private static <T> String list(String title, List<T> items, Function<T, String> text, String filter, int limit) {
        List<String> lines = items.stream().map(text)
            .filter(line -> filter == null || filter.isBlank() || contains(line, filter)).sorted().toList();
        if (lines.isEmpty()) {
            return items.isEmpty() ? "No " + title.toLowerCase(Locale.ROOT).replace("api", "API") + " found.\n"
                : "None of the " + items.size() + " " + title.toLowerCase(Locale.ROOT).replace("api", "API")
                    + " match \"" + filter + "\".\n";
        }
        StringBuilder sb = new StringBuilder();
        section(sb, title, lines, limit);
        return sb.toString().strip() + "\n";
    }

    private static void section(StringBuilder sb, String title, List<String> lines, int limit) {
        if (lines.isEmpty()) {
            return;
        }
        sb.append("\n## ").append(title).append(" (").append(lines.size()).append(")\n\n");
        lines.stream().limit(limit).forEach(line -> sb.append("- ").append(line.replace("\n", " ")).append('\n'));
        if (lines.size() > limit) {
            sb.append("- … and ").append(lines.size() - limit).append(" more\n");
        }
    }

    private static List<String> distinct(List<String> lines) {
        return List.copyOf(new LinkedHashSet<>(lines.stream().sorted().toList()));
    }

    private static String describe(Component component) {
        StringBuilder sb = new StringBuilder(component.name());
        String details = Stream.of(component.technology(), component.repository())
            .filter(text -> text != null && !text.isBlank()).collect(Collectors.joining(", "));
        return details.isEmpty() ? sb.toString() : sb.append(" (").append(details).append(')').toString();
    }

    private String describe(ApiEndpoint endpoint) {
        StringBuilder sb = new StringBuilder(endpoint.method() == null ? endpoint.type().name() : endpoint.method())
            .append(' ').append(endpoint.path()).append(" in ").append(name(endpoint.componentId()));
        append(sb, ", request: ", endpoint.requestSchema());
        append(sb, ", response: ", endpoint.responseSchema());
        append(sb, ", authentication: ", endpoint.authentication());
        return sb.toString();
    }

    private String describe(DataEntity entity) {
        StringBuilder sb = new StringBuilder(entity.name());
        String component = name(entity.componentId());
        if (!component.equals(entity.name())) {
            sb.append(" in ").append(component);
        }
        append(sb, ", key: ", entity.primaryKey());
        String fields = entity.fields().stream().limit(MAX_FIELDS)
            .map(field -> field.name() + " " + field.dataType() + (field.nullable() ? "?" : ""))
            .collect(Collectors.joining(", "));
        append(sb, ", fields: ", fields);
        if (entity.fields().size() > MAX_FIELDS) {
            sb.append(" and ").append(entity.fields().size() - MAX_FIELDS).append(" more");
        }
        return sb.toString();
    }

    private String describe(MessageFlow flow) {
        StringBuilder sb = new StringBuilder(flow.publisherComponentId() == null
            ? "unknown publisher" : name(flow.publisherComponentId()))
            .append(" → ").append(flow.topic()).append(" → ")
            .append(flow.subscriberComponentId() == null ? "unknown subscriber" : name(flow.subscriberComponentId()));
        append(sb, ", broker: ", flow.broker());
        append(sb, ", message: ", flow.messageType());
        return sb.toString();
    }

    private static void append(StringBuilder sb, String label, String value) {
        if (value != null && !value.isBlank()) {
            sb.append(label).append(value);
        }
    }

    private boolean isNamed(String id, String search) {
        return name(id).equalsIgnoreCase(search)
            || isPackage(id) && id.substring(id.indexOf(PACKAGE_SEPARATOR) + 1).equalsIgnoreCase(search);
    }

    /** Packages have IDs such as {@code order-service:shop.orders}. */
    private static boolean isPackage(String id) {
        return id.indexOf(PACKAGE_SEPARATOR) > 0;
    }

    private String name(String id) {
        return names.getOrDefault(id, id);
    }

    private static String kind(Relationship relationship) {
        return " (" + relationship.type().name().toLowerCase(Locale.ROOT).replace('_', ' ') + ")";
    }

    private static String library(Dependency dependency) {
        return dependency.groupId() + ":" + dependency.artifactId();
    }

    private static String version(Dependency dependency) {
        return dependency.version() == null ? "" : " " + dependency.version();
    }

    private static boolean contains(String text, String search) {
        return text.toLowerCase(Locale.ROOT).contains(search.toLowerCase(Locale.ROOT));
    }
}
