package com.docarchitect.core.util;

import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.model.Relationship;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Finds the entity that a relationship means when it only has the name of a class or table.
 *
 * <p>Code refers to a class by its simple name, but the ID of an entity can have the package too. Several services can have an entity
 * with the same name, so the one that is nearest to the source is taken.</p>
 */
public final class TableReferences {

    private final Set<String> ids = new HashSet<>();
    private final Map<String, List<DataEntity>> byName = new HashMap<>();
    private final Map<String, DataEntity> byId = new HashMap<>();

    /**
     * Creates references to entities.
     *
     * @param entities all tables and collections
     */
    public TableReferences(List<DataEntity> entities) {
        for (DataEntity entity : entities) {
            ids.add(entity.componentId());
            byId.putIfAbsent(entity.componentId(), entity);
            Stream.of(simple(entity.componentId()), simple(entity.name())).distinct().forEach(name -> byName.computeIfAbsent(name, key -> new ArrayList<>()).add(entity));
        }
    }

    /**
     * Returns a relationship with the ID of the entity that it goes to.
     *
     * @param link relationship from an entity
     * @return the same relationship if it starts somewhere else, already has an ID, or has an unknown target
     */
    public Relationship resolve(Relationship link) {
        DataEntity source = byId.get(link.sourceId());
        if (source == null || ids.contains(link.targetId())) {
            return link;
        }
        return byName.getOrDefault(simple(link.targetId()), List.of()).stream().max(Comparator.comparingInt(target -> shared(source, target)))
            .map(target -> new Relationship(link.sourceId(), target.componentId(), link.type(), link.description(), link.technology())).orElse(link);
    }

    private static int shared(DataEntity one, DataEntity other) {
        return shared(one.componentId(), other.componentId()) + (one.source() == null || other.source() == null ? 0 : shared(one.source(), other.source()));
    }

    private static int shared(String one, String other) {
        int length = 0;
        while (length < Math.min(one.length(), other.length()) && one.charAt(length) == other.charAt(length)) {
            length++;
        }
        return length;
    }

    private static String simple(String name) {
        return name.substring(Math.max(name.lastIndexOf('.'), name.lastIndexOf('\\')) + 1).toLowerCase(Locale.ROOT);
    }
}
