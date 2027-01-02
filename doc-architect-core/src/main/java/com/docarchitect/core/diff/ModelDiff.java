package com.docarchitect.core.diff;

import com.docarchitect.core.diff.ModelChange.Kind;
import com.docarchitect.core.diff.ModelChange.Severity;
import com.docarchitect.core.model.ApiSchema;
import com.docarchitect.core.model.ArchitectureModel;
import com.docarchitect.core.model.Component;
import com.docarchitect.core.model.ComponentType;
import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.model.Dependency;
import com.docarchitect.core.model.MessageFlow;
import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.model.RelationshipType;
import com.docarchitect.core.util.DependencyCycles;
import com.docarchitect.core.util.EntityLookup;
import com.docarchitect.core.util.EventMap;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Compares two architecture models.
 *
 * <p>Changes that consumers may not survive are {@link Severity#BREAKING}, such as removed
 * endpoints, tables and columns. Changes to the structure of the system are
 * {@link Severity#SIGNIFICANT}, such as new libraries, new dependencies between components, new
 * tables and circular dependencies. Everything else is {@link Severity#MINOR}.
 */
public final class ModelDiff {

    private static final Pattern MAJOR_VERSION = Pattern.compile("^[^\\d$]*(\\d+)");

    private final Map<String, String> names = new LinkedHashMap<>();
    private final List<ModelChange> changes = new ArrayList<>();
    private final ArchitectureModel baseline;
    private final ArchitectureModel current;

    private ModelDiff(ArchitectureModel baseline, ArchitectureModel current) {
        this.baseline = baseline;
        this.current = current;
        baseline.components().forEach(component -> names.put(component.id(), component.name()));
        current.components().forEach(component -> names.put(component.id(), component.name()));
    }

    /**
     * Compares a current model with a baseline.
     *
     * @param baseline earlier model
     * @param current model to compare
     * @return changes grouped by category
     */
    public static List<ModelChange> compare(ArchitectureModel baseline, ArchitectureModel current) {
        ModelDiff diff = new ModelDiff(baseline, current);
        diff.compareComponents();
        diff.compareRelationships();
        diff.compareDeployments();
        diff.compareEndpoints();
        diff.compareApiSchemas();
        diff.compareEntities();
        diff.compareMessageFlows();
        diff.compareDependencies();
        return diff.changes;
    }

    private void compareComponents() {
        // Classes such as Spring services come and go. Projects and services are the structure.
        Predicate<Component> isClass = component -> component.metadata().containsKey("fullyQualifiedName");
        compare("Component", baseline.components(), current.components(),
            component -> isClass.test(component) ? Severity.MINOR : Severity.SIGNIFICANT,
            component -> isClass.test(component) ? Severity.MINOR : Severity.BREAKING,
            Component::id, Component::name,
            (before, after) -> describe(
                property("type", before.type(), after.type(), Severity.MINOR),
                property("technology", before.technology(), after.technology(), Severity.SIGNIFICANT)));
    }

    private void compareRelationships() {
        compareRelationships("Internal dependency",
            relationship -> relationship.type() != RelationshipType.CALLS);
        comparePackages();
        compareRelationships("Service call", relationship -> relationship.type() == RelationshipType.CALLS);

        compareCycles(componentRelationships(baseline), componentRelationships(current));
        List<Relationship> before = packageRelationships(baseline);
        List<Relationship> after = packageRelationships(current);
        if (!baseline.components().isEmpty()) {
            // A version that couldn't read a language saved none of its packages, so its circles aren't new
            Set<String> knownLanguages = before.stream().map(dependency -> String.valueOf(dependency.technology()))
                .collect(Collectors.toSet());
            after = after.stream()
                .filter(dependency -> knownLanguages.contains(String.valueOf(dependency.technology()))).toList();
        }
        compareCycles(before, after);
        comparePairs(before, after);
    }

    /** Compares what runs, such as services and databases. Messages are compared as flows, with their topics. */
    private void compareDeployments() {
        if (baseline.deployment().isEmpty() && !baseline.components().isEmpty()) {
            return; // Saved by a version that didn't know what runs
        }
        Map<String, String> containers = Stream.of(baseline, current)
            .flatMap(model -> model.deployment().containers().stream())
            .collect(Collectors.toMap(Component::id, Component::name, (first, second) -> second));
        compare("Container", baseline.deployment().containers(), current.deployment().containers(),
            container -> Severity.SIGNIFICANT, container -> Severity.BREAKING, Component::id,
            container -> container.name() + (container.type() == ComponentType.SERVICE ? ""
                : " (" + container.type().name().toLowerCase(Locale.ROOT).replace('_', ' ') + ")"),
            (before, after) -> describe(
                property("type", before.type(), after.type(), Severity.SIGNIFICANT),
                property("technology", before.technology(), after.technology(), Severity.SIGNIFICANT)));
        compare("Container connection", connections(baseline), connections(current),
            relationship -> Severity.SIGNIFICANT, relationship -> Severity.SIGNIFICANT,
            relationship -> relationship.sourceId() + " " + relationship.targetId(),
            relationship -> containers.getOrDefault(relationship.sourceId(), relationship.sourceId()) + " → "
                + containers.getOrDefault(relationship.targetId(), relationship.targetId()),
            (before, after) -> List.of());
    }

    private static List<Relationship> connections(ArchitectureModel model) {
        return model.deployment().relationships().stream().filter(relationship -> relationship.type() == RelationshipType.CALLS
            || relationship.type() == RelationshipType.USES).toList();
    }

    private void compareCycles(List<Relationship> before, List<Relationship> after) {
        List<Set<String>> knownCycles = new DependencyCycles(before).groups();
        DependencyCycles cycles = new DependencyCycles(after);
        Set<List<String>> knownDependencies = before.stream().map(ModelDiff::ends).collect(Collectors.toSet());
        for (Set<String> group : cycles.groups()) {
            if (knownCycles.stream().noneMatch(known -> known.containsAll(group))) {
                // Show the new dependency that closes the circle, because the group can also have old circles
                List<String> path = after.stream()
                    .filter(relationship -> group.containsAll(ends(relationship)))
                    .filter(relationship -> !knownDependencies.contains(ends(relationship)))
                    .flatMap(relationship -> cycles.pathThrough(relationship).stream())
                    .findFirst().orElseGet(() -> cycles.path(group));
                changes.add(new ModelChange(Kind.ADDED, "Circular dependency",
                    path.stream().map(this::name).collect(Collectors.joining(" → ")), "", Severity.SIGNIFICANT));
            }
        }
    }

    /** Finds packages that now use each other, although both were in the same large circle before. */
    private void comparePairs(List<Relationship> before, List<Relationship> after) {
        DependencyCycles known = new DependencyCycles(before);
        List<Set<String>> knownGroups = known.groups();
        Set<DependencyCycles.Pair> knownPairs = Set.copyOf(known.pairs());
        new DependencyCycles(after).pairs().stream().filter(pair -> !knownPairs.contains(pair))
            .filter(pair -> knownGroups.stream().anyMatch(group -> group.containsAll(List.of(pair.first(), pair.second()))))
            .forEach(pair -> changes.add(new ModelChange(Kind.ADDED, "Circular dependency",
                pair.first() + " → " + pair.second() + " → " + pair.first(), "", Severity.SIGNIFICANT)));
    }

    private void comparePackages() {
        List<Relationship> before = packageRelationships(baseline);
        // New code brings new dependencies. A new dependency between existing packages changes the structure.
        Set<String> knownPackages = before.stream().flatMap(relationship -> ends(relationship).stream())
            .collect(Collectors.toSet());
        compare("Package dependency", before, packageRelationships(current),
            relationship -> knownPackages.containsAll(ends(relationship)) ? Severity.SIGNIFICANT : Severity.MINOR,
            relationship -> Severity.MINOR,
            relationship -> relationship.sourceId() + " " + relationship.targetId(),
            relationship -> relationship.sourceId() + " → " + relationship.targetId(),
            (oldDependency, newDependency) -> List.of());
    }

    private static List<String> ends(Relationship relationship) {
        return List.of(relationship.sourceId(), relationship.targetId());
    }

    private void compareRelationships(String category, Predicate<Relationship> filter) {
        compare(category,
            componentRelationships(baseline).stream().filter(filter).toList(),
            componentRelationships(current).stream().filter(filter).toList(),
            relationship -> Severity.SIGNIFICANT, relationship -> Severity.SIGNIFICANT,
            relationship -> relationship.sourceId() + " " + relationship.targetId(),
            relationship -> name(relationship.sourceId()) + " → " + name(relationship.targetId()),
            (before, after) -> describe(
                property("technology", before.technology(), after.technology(), Severity.MINOR)));
    }

    private void compareEndpoints() {
        compare("API endpoint", baseline.apiEndpoints(), current.apiEndpoints(),
            endpoint -> Severity.MINOR, endpoint -> Severity.BREAKING,
            endpoint -> endpoint.componentId() + " " + endpoint.type() + " " + endpoint.method() + " " + endpoint.path(),
            endpoint -> (endpoint.method() == null ? endpoint.type() : endpoint.method()) + " " + endpoint.path()
                + " (" + name(endpoint.componentId()) + ")",
            (before, after) -> describe(
                property("request", before.requestSchema(), after.requestSchema(), Severity.BREAKING),
                property("response", before.responseSchema(), after.responseSchema(), Severity.BREAKING),
                property("authentication", before.authentication(), after.authentication(), Severity.BREAKING)));
    }

    private void compareApiSchemas() {
        // A file can move without a change to the API, so the name is enough if it is unique
        Map<String, Long> uses = Stream.of(baseline, current)
            .flatMap(model -> model.apiSchemas().stream().map(ApiSchema::name).collect(
                Collectors.groupingBy(name -> name, Collectors.counting())).entrySet().stream())
            .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue, Math::max));
        compare("API type", baseline.apiSchemas(), current.apiSchemas(),
            schema -> Severity.MINOR, schema -> Severity.MINOR,
            schema -> uses.get(schema.name()) > 1 ? schema.name() + " " + schema.sourceFile() : schema.name(),
            schema -> uses.get(schema.name()) > 1 ? schema.name() + " (" + schema.sourceFile() + ")" : schema.name(),
            ModelDiff::compareApiSchema);
    }

    private static List<Detail> compareApiSchema(ApiSchema before, ApiSchema after) {
        List<Detail> details = compareFields(before.fields(), after.fields());
        before.values().stream().filter(value -> !after.values().contains(value))
            .forEach(value -> details.add(new Detail("removed value " + value, Severity.BREAKING)));
        after.values().stream().filter(value -> !before.values().contains(value))
            .forEach(value -> details.add(new Detail("added value " + value, Severity.MINOR)));
        return details;
    }

    private void compareEntities() {
        compare("Data entity", baseline.dataEntities(), current.dataEntities(),
            entity -> Severity.SIGNIFICANT, entity -> Severity.BREAKING,
            entity -> entity.componentId() + " " + entity.name(), DataEntity::name, ModelDiff::compareEntity);
        compare("Entity relationship", entityRelationships(baseline), entityRelationships(current),
            relationship -> Severity.SIGNIFICANT, relationship -> Severity.SIGNIFICANT,
            relationship -> relationship.sourceId() + " " + relationship.targetId(),
            relationship -> simpleName(relationship.sourceId()) + " → " + simpleName(relationship.targetId()),
            (before, after) -> describe(
                property("kind", before.description(), after.description(), Severity.SIGNIFICANT)));
    }

    private void compareMessageFlows() {
        compare("Message flow", asynchronousFlows(baseline), asynchronousFlows(current),
            flow -> Severity.SIGNIFICANT, flow -> Severity.BREAKING,
            ModelDiff::key,
            flow -> flow.topic() + " (" + name(flow.publisherComponentId()) + " → "
                + name(flow.subscriberComponentId()) + ")",
            (before, after) -> describe(
                property("message type", before.messageType(), after.messageType(), Severity.BREAKING)));
    }

    private void compareDependencies() {
        Function<Dependency, Severity> severity = dependency ->
            "test".equals(dependency.scope()) ? Severity.MINOR : Severity.SIGNIFICANT;
        compare("External dependency", baseline.dependencies(), current.dependencies(), severity, severity,
            dependency -> dependency.sourceComponentId() + " " + dependency.groupId() + ":" + dependency.artifactId(),
            dependency -> dependency.groupId() + ":" + dependency.artifactId()
                + " (" + name(dependency.sourceComponentId()) + ")",
            (before, after) -> describe(
                property("version", before.version(), after.version(),
                    isMajorChange(before.version(), after.version()) ? severity.apply(after) : Severity.MINOR),
                property("scope", before.scope(), after.scope(), Severity.MINOR)));
    }

    private static boolean isMajorChange(String before, String after) {
        if (before == null || after == null) {
            return false;
        }
        Matcher oldVersion = MAJOR_VERSION.matcher(before);
        Matcher newVersion = MAJOR_VERSION.matcher(after);
        return oldVersion.find() && newVersion.find() && !oldVersion.group(1).equals(newVersion.group(1));
    }

    private String name(String id) {
        return id == null ? "unknown" : names.getOrDefault(id, id);
    }

    private static String simpleName(String className) {
        return className.substring(className.lastIndexOf('.') + 1);
    }

    private static List<Relationship> componentRelationships(ArchitectureModel model) {
        EntityLookup entities = new EntityLookup(model.dataEntities());
        return model.relationships().stream()
            .filter(relationship -> relationship.type() != RelationshipType.IMPORTS)
            .filter(relationship -> !entities.connectsEntities(relationship)).toList();
    }

    private static List<Relationship> packageRelationships(ArchitectureModel model) {
        return model.relationships().stream()
            .filter(relationship -> relationship.type() == RelationshipType.IMPORTS).toList();
    }

    private static List<Relationship> entityRelationships(ArchitectureModel model) {
        EntityLookup entities = new EntityLookup(model.dataEntities());
        return model.relationships().stream().filter(entities::connectsEntities).toList();
    }

    /** Leaves out flows derived from REST endpoints, because the endpoints are compared themselves. */
    private static List<MessageFlow> asynchronousFlows(ArchitectureModel model) {
        // A component can exchange several types over one topic. Together they are one flow, whatever their order is
        Map<String, List<MessageFlow>> flows = model.messageFlows().stream()
            .filter(EventMap::isAsynchronous)
            .collect(Collectors.groupingBy(ModelDiff::key, TreeMap::new, Collectors.toList()));
        return flows.values().stream().map(same -> {
            MessageFlow flow = same.getFirst();
            String types = same.stream().map(MessageFlow::messageType).filter(Objects::nonNull).distinct().sorted()
                .collect(Collectors.joining(", "));
            return new MessageFlow(flow.publisherComponentId(), flow.subscriberComponentId(), flow.topic(),
                types.isEmpty() ? null : types, flow.schema(), flow.broker());
        }).toList();
    }

    private static String key(MessageFlow flow) {
        return flow.topic() + " " + flow.broker() + " " + flow.publisherComponentId() + " " + flow.subscriberComponentId();
    }

    private record Detail(String text, Severity severity) {}

    private <T> void compare(
        String category, List<T> before, List<T> after, Function<T, Severity> whenAdded, Function<T, Severity> whenRemoved,
        Function<T, String> key, Function<T, String> subject, BiFunction<T, T, List<Detail>> compareProperties
    ) {
        Map<String, T> oldItems = index(before, key);
        Map<String, T> newItems = index(after, key);
        oldItems.forEach((id, oldItem) -> {
            T newItem = newItems.get(id);
            if (newItem == null) {
                changes.add(new ModelChange(Kind.REMOVED, category, subject.apply(oldItem), "", whenRemoved.apply(oldItem)));
                return;
            }
            List<Detail> details = compareProperties.apply(oldItem, newItem);
            if (!details.isEmpty()) {
                changes.add(new ModelChange(Kind.CHANGED, category, subject.apply(newItem),
                    details.stream().map(Detail::text).collect(Collectors.joining("; ")),
                    details.stream().map(Detail::severity).max(Severity::compareTo).orElseThrow()));
            }
        });
        newItems.forEach((id, newItem) -> {
            if (!oldItems.containsKey(id)) {
                changes.add(new ModelChange(Kind.ADDED, category, subject.apply(newItem), "", whenAdded.apply(newItem)));
            }
        });
    }

    private static <T> Map<String, T> index(List<T> items, Function<T, String> key) {
        return items.stream().collect(Collectors.toMap(key, item -> item, (first, second) -> first, TreeMap::new));
    }

    private static List<Detail> compareEntity(DataEntity before, DataEntity after) {
        List<Detail> details = describe(
            property("primary key", before.primaryKey(), after.primaryKey(), Severity.BREAKING),
            property("kind", before.type(), after.type(), Severity.BREAKING));
        details.addAll(compareFields(before.fields(), after.fields()));
        return details;
    }

    private static List<Detail> compareFields(List<DataEntity.Field> before, List<DataEntity.Field> after) {
        List<Detail> details = new ArrayList<>();
        Map<String, DataEntity.Field> oldFields = index(before, DataEntity.Field::name);
        Map<String, DataEntity.Field> newFields = index(after, DataEntity.Field::name);
        oldFields.forEach((fieldName, field) -> {
            DataEntity.Field newField = newFields.get(fieldName);
            if (newField == null) {
                details.add(new Detail("removed field " + fieldName, Severity.BREAKING));
                return;
            }
            details.addAll(describe(
                property("type of " + fieldName, field.dataType(), newField.dataType(), Severity.BREAKING)));
            if (field.nullable() != newField.nullable()) {
                details.add(newField.nullable()
                    ? new Detail(fieldName + " is now optional", Severity.SIGNIFICANT)
                    : new Detail(fieldName + " is now required", Severity.BREAKING));
            }
        });
        newFields.forEach((fieldName, field) -> {
            if (!oldFields.containsKey(fieldName)) {
                details.add(field.nullable()
                    ? new Detail("added field " + fieldName, Severity.MINOR)
                    : new Detail("added required field " + fieldName, Severity.SIGNIFICANT));
            }
        });
        return details;
    }

    private static Detail property(String name, Object before, Object after, Severity severity) {
        return Objects.equals(before, after) ? null
            : new Detail(name + ": " + orNone(before) + " → " + orNone(after), severity);
    }

    private static String orNone(Object value) {
        return value == null ? "none" : value.toString();
    }

    private static List<Detail> describe(Detail... details) {
        List<Detail> result = new ArrayList<>();
        for (Detail detail : details) {
            if (detail != null) {
                result.add(detail);
            }
        }
        return result;
    }
}
