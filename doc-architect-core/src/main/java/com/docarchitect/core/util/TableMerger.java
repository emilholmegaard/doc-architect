package com.docarchitect.core.util;

import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.model.Relationship;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Merges tables that are both in SQL files and in code, such as a migration and the entity class for the same table.
 *
 * @param entities tables, each once
 * @param relationships relationships between the remaining tables
 */
public record TableMerger(List<DataEntity> entities, List<Relationship> relationships) {

    private static final String SQL = "SQL";

    /**
     * Merges tables with the same name. The entity in code stays, because other findings refer to it. It gets the columns from
     * SQL if there are more of them.
     *
     * @param code entities found in code
     * @param sql entities found in SQL files
     * @param relationships relationships of both
     * @return merged tables and relationships
     */
    public static TableMerger merge(List<DataEntity> code, List<DataEntity> sql, List<Relationship> relationships) {
        Map<String, DataEntity> sqlByName = new HashMap<>();
        sql.forEach(table -> sqlByName.putIfAbsent(key(table.name()), table));
        List<DataEntity> entities = new ArrayList<>();
        Map<String, String> renamed = new HashMap<>();
        for (DataEntity entity : code) {
            DataEntity table = sqlByName.get(key(entity.name()));
            if (table != null) {
                renamed.put(table.name(), entity.componentId());
            }
            entities.add(table == null || table.fields().size() <= entity.fields().size() ? entity : new DataEntity(
                entity.componentId(), entity.name(), entity.type(), table.fields(), table.primaryKey(), entity.description(),
                table.indexes().isEmpty() ? entity.indexes() : table.indexes(), entity.source()));
        }
        sql.stream().filter(table -> !renamed.containsKey(sqlByName.get(key(table.name())).name())).forEach(entities::add);
        List<Relationship> links = relationships.stream().map(link -> !SQL.equals(link.technology()) ? link : new Relationship(
            renamed.getOrDefault(link.sourceId(), link.sourceId()), renamed.getOrDefault(link.targetId(), link.targetId()),
            link.type(), link.description(), link.technology())).toList();
        // The database knows best which of two tables has the key. Code often describes it from both sides.
        Set<List<String>> keys = new HashSet<>();
        links.stream().filter(link -> SQL.equals(link.technology())).forEach(link ->
            keys.addAll(List.of(List.of(link.sourceId(), link.targetId()), List.of(link.targetId(), link.sourceId()))));
        return new TableMerger(entities, links.stream().filter(link -> SQL.equals(link.technology())
            || !keys.contains(List.of(link.sourceId(), link.targetId()))).toList());
    }

    private static String key(String name) {
        return name.toLowerCase(Locale.ROOT);
    }
}
