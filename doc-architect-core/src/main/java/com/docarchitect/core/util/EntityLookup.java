package com.docarchitect.core.util;

import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.model.RelationshipType;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Finds data entities by the names that relationships use for them.
 *
 * <p>Scanners refer to an entity by its class name, with or without the package, or by its table name.
 */
public final class EntityLookup {

    private final Map<String, DataEntity> entities = new HashMap<>();

    /**
     * Creates a lookup.
     *
     * @param dataEntities all entities in the model
     */
    public EntityLookup(List<DataEntity> dataEntities) {
        // Full names first, so a short name never hides another entity's full name
        dataEntities.forEach(entity -> entities.putIfAbsent(entity.componentId(), entity));
        dataEntities.forEach(entity -> {
            entities.putIfAbsent(entity.componentId().substring(entity.componentId().lastIndexOf('.') + 1), entity);
            entities.putIfAbsent(entity.name(), entity);
        });
    }

    /**
     * Finds an entity.
     *
     * @param reference class name or table name
     * @return the entity, if there is one
     */
    public Optional<DataEntity> find(String reference) {
        return Optional.ofNullable(entities.get(reference));
    }

    /**
     * Tells relationships between tables from dependencies between components.
     *
     * @param relationship the relationship
     * @return whether both ends are data entities
     */
    public boolean connectsEntities(Relationship relationship) {
        return relationship.type() != RelationshipType.IMPORTS
            && entities.containsKey(relationship.sourceId()) && entities.containsKey(relationship.targetId());
    }
}
