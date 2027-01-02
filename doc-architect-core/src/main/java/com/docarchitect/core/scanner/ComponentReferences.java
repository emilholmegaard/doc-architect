package com.docarchitect.core.scanner;

import com.docarchitect.core.model.ApiEndpoint;
import com.docarchitect.core.model.Component;
import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.model.Dependency;
import com.docarchitect.core.model.MessageFlow;
import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.model.RelationshipType;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Links findings from different scanners to the components they belong to.
 *
 * <p>Scanners run independently, so many of them refer to a component by its class name or project
 * name and not by the ID another scanner gave it. This class replaces such references with the
 * component ID. References that don't match exactly one component are kept as they are.
 */
public final class ComponentReferences {

    /** Metadata keys that hold another unique name of the component. */
    private static final List<String> ALIAS_KEYS = List.of("fullyQualifiedName", "modulePath");

    /** An action of a Rails controller, such as {@code webhooks/line#process}. */
    private static final Pattern RAILS_ACTION = Pattern.compile("([a-z][\\w/]*)#\\w+");

    private final Map<String, String> idsByAlias = new HashMap<>();
    /** Rails controllers by their names in lower case without punctuation. */
    private final Map<String, String> controllers = new HashMap<>();

    /**
     * Creates references to the given components.
     *
     * @param components all components in the project
     */
    public ComponentReferences(List<Component> components) {
        Set<String> ambiguous = new HashSet<>();
        for (Component component : components) {
            addAlias(component.name(), component.id(), ambiguous);
            for (String key : ALIAS_KEYS) {
                if (component.metadata().containsKey(key)) {
                    addAlias(component.metadata().get(key), component.id(), ambiguous);
                }
            }
        }
        ambiguous.forEach(idsByAlias::remove);
        components.stream().filter(component -> component.name().endsWith("Controller") && "ruby".equals(component.technology()))
            .forEach(component -> controllers.putIfAbsent(plain(component.name()), component.id()));
        components.forEach(component -> idsByAlias.put(component.id(), component.id()));
    }

    private static String plain(String name) {
        return name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    private void addAlias(String alias, String id, Set<String> ambiguous) {
        String existing = idsByAlias.putIfAbsent(alias, id);
        if (existing != null && !existing.equals(id)) {
            ambiguous.add(alias);
        }
    }

    /**
     * Returns the component ID for a reference.
     *
     * @param reference component ID, name, class name or module path; may be null
     * @return the component ID, or the reference itself if no single component matches
     */
    public String resolve(String reference) {
        return reference == null ? null : idsByAlias.getOrDefault(reference, reference);
    }

    /**
     * Links a dependency to its source component.
     *
     * @param dependency the dependency
     * @return dependency with a resolved source
     */
    public Dependency link(Dependency dependency) {
        return new Dependency(resolve(dependency.sourceComponentId()), dependency.groupId(), dependency.artifactId(),
            dependency.version(), dependency.scope(), dependency.direct());
    }

    /**
     * Links an API endpoint to its component.
     *
     * @param endpoint the endpoint
     * @return endpoint with a resolved component
     */
    public ApiEndpoint link(ApiEndpoint endpoint) {
        // Rails has its routes in one file, which isn't a component
        Matcher action = RAILS_ACTION.matcher(String.valueOf(endpoint.description()));
        String controller = !idsByAlias.containsKey(endpoint.componentId()) && action.matches()
            ? controllers.get(plain(action.group(1)) + "controller") : null;
        return new ApiEndpoint(controller != null ? controller : resolve(endpoint.componentId()), endpoint.type(), endpoint.path(), endpoint.method(),
            endpoint.description(), endpoint.requestSchema(), endpoint.responseSchema(), endpoint.authentication());
    }

    /**
     * Links a message flow to its publisher and subscriber.
     *
     * @param flow the message flow
     * @return flow with resolved components
     */
    public MessageFlow link(MessageFlow flow) {
        return new MessageFlow(resolve(flow.publisherComponentId()), resolve(flow.subscriberComponentId()),
            flow.topic(), flow.messageType(), flow.schema(), flow.broker(), flow.publishedIn(), flow.subscribedIn());
    }

    /**
     * Links a data entity to its component.
     *
     * @param entity the data entity
     * @return entity with a resolved component
     */
    public DataEntity link(DataEntity entity) {
        return new DataEntity(resolve(entity.componentId()), entity.name(), entity.type(), entity.fields(),
            entity.primaryKey(), entity.description(), entity.indexes(), entity.source());
    }

    /**
     * Links both ends of a relationship.
     *
     * @param relationship the relationship
     * @return relationship with resolved ends
     */
    public Relationship link(Relationship relationship) {
        if (relationship.type() == RelationshipType.IMPORTS) {
            return relationship; // Package names, which can equal the name of a component
        }
        return new Relationship(resolve(relationship.sourceId()), resolve(relationship.targetId()),
            relationship.type(), relationship.description(), relationship.technology());
    }
}
