package com.docarchitect.core.diff;

import com.docarchitect.core.diff.ModelChange.Kind;
import com.docarchitect.core.model.ArchitectureModel;
import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.model.MessageFlow;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Compares two architecture models.
 *
 * <p>These changes count as breaking: removed components, API endpoints, data entities, fields and
 * message flows, and changed request, response, authentication, field and message types.
 * Dependency changes are reported but never count as breaking.
 */
public final class ModelDiff {

    private static final Set<String> REST_BROKERS = Set.of("rest-event", "restful-crud");

    private ModelDiff() {
        // Utility class
    }

    /**
     * Compares a current model with a baseline.
     *
     * @param baseline earlier model
     * @param current model to compare
     * @return changes grouped by category
     */
    public static List<ModelChange> compare(ArchitectureModel baseline, ArchitectureModel current) {
        List<ModelChange> changes = new ArrayList<>();
        Map<String, String> names = new LinkedHashMap<>();
        baseline.components().forEach(component -> names.put(component.id(), component.name()));
        current.components().forEach(component -> names.put(component.id(), component.name()));
        Function<String, String> name = id -> id == null ? "unknown" : names.getOrDefault(id, id);

        compare("Component", baseline.components(), current.components(), true, changes,
            component -> component.id(),
            component -> component.name(),
            (before, after) -> describe(property("type", before.type(), after.type(), false),
                property("technology", before.technology(), after.technology(), false)));
        compare("API endpoint", baseline.apiEndpoints(), current.apiEndpoints(), true, changes,
            endpoint -> endpoint.componentId() + " " + endpoint.type() + " " + endpoint.method() + " " + endpoint.path(),
            endpoint -> (endpoint.method() == null ? endpoint.type() : endpoint.method()) + " " + endpoint.path()
                + " (" + name.apply(endpoint.componentId()) + ")",
            (before, after) -> describe(property("request", before.requestSchema(), after.requestSchema(), true),
                property("response", before.responseSchema(), after.responseSchema(), true),
                property("authentication", before.authentication(), after.authentication(), true)));
        compare("Data entity", baseline.dataEntities(), current.dataEntities(), true, changes,
            entity -> entity.componentId() + " " + entity.name(),
            DataEntity::name,
            ModelDiff::compareFields);
        compare("Message flow", asynchronousFlows(baseline), asynchronousFlows(current), true, changes,
            flow -> flow.topic() + " " + flow.broker() + " " + flow.publisherComponentId() + " " + flow.subscriberComponentId(),
            flow -> flow.topic() + " (" + name.apply(flow.publisherComponentId()) + " → "
                + name.apply(flow.subscriberComponentId()) + ")",
            (before, after) -> describe(property("message type", before.messageType(), after.messageType(), true)));
        compare("Dependency", baseline.dependencies(), current.dependencies(), false, changes,
            dependency -> dependency.sourceComponentId() + " " + dependency.groupId() + ":" + dependency.artifactId(),
            dependency -> dependency.groupId() + ":" + dependency.artifactId()
                + " (" + name.apply(dependency.sourceComponentId()) + ")",
            (before, after) -> describe(property("version", before.version(), after.version(), false),
                property("scope", before.scope(), after.scope(), false)));
        return changes;
    }

    /** Leaves out flows derived from REST endpoints, because the endpoints are compared themselves. */
    private static List<MessageFlow> asynchronousFlows(ArchitectureModel model) {
        return model.messageFlows().stream().filter(flow -> !REST_BROKERS.contains(String.valueOf(flow.broker()))).toList();
    }

    private record Detail(String text, boolean breaking) {}

    private static <T> void compare(
        String category, List<T> before, List<T> after, boolean removalIsBreaking, List<ModelChange> changes,
        Function<T, String> key, Function<T, String> subject, BiFunction<T, T, List<Detail>> compareProperties
    ) {
        Map<String, T> oldItems = index(before, key);
        Map<String, T> newItems = index(after, key);
        oldItems.forEach((id, oldItem) -> {
            T newItem = newItems.get(id);
            if (newItem == null) {
                changes.add(new ModelChange(Kind.REMOVED, category, subject.apply(oldItem), "", removalIsBreaking));
                return;
            }
            List<Detail> details = compareProperties.apply(oldItem, newItem);
            if (!details.isEmpty()) {
                changes.add(new ModelChange(Kind.CHANGED, category, subject.apply(newItem),
                    details.stream().map(Detail::text).collect(Collectors.joining("; ")),
                    details.stream().anyMatch(Detail::breaking)));
            }
        });
        newItems.forEach((id, newItem) -> {
            if (!oldItems.containsKey(id)) {
                changes.add(new ModelChange(Kind.ADDED, category, subject.apply(newItem), "", false));
            }
        });
    }

    private static <T> Map<String, T> index(List<T> items, Function<T, String> key) {
        return items.stream().collect(Collectors.toMap(key, item -> item, (first, second) -> first, TreeMap::new));
    }

    private static List<Detail> compareFields(DataEntity before, DataEntity after) {
        List<Detail> details = new ArrayList<>();
        Map<String, DataEntity.Field> oldFields = index(before.fields(), DataEntity.Field::name);
        Map<String, DataEntity.Field> newFields = index(after.fields(), DataEntity.Field::name);
        oldFields.forEach((fieldName, field) -> {
            DataEntity.Field newField = newFields.get(fieldName);
            if (newField == null) {
                details.add(new Detail("removed field " + fieldName, true));
            } else {
                details.addAll(describe(
                    property("type of " + fieldName, field.dataType(), newField.dataType(), true)));
            }
        });
        newFields.keySet().stream()
            .filter(fieldName -> !oldFields.containsKey(fieldName))
            .forEach(fieldName -> details.add(new Detail("added field " + fieldName, false)));
        return details;
    }

    private static Detail property(String name, Object before, Object after, boolean breaking) {
        return Objects.equals(before, after) ? null : new Detail(name + ": " + before + " → " + after, breaking);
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
