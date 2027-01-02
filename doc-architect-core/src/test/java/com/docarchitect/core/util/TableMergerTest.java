package com.docarchitect.core.util;

import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.model.RelationshipType;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class TableMergerTest {

    @Test
    void merge_withTheSameTableInCodeAndSql_keepsTheEntityWithAllColumns() {
        TableMerger merged = TableMerger.merge(
            List.of(table("User", "users", "id"), table("Team", "teams", "id", "name")),
            List.of(table("V1", "Users", "id", "email"), table("V1", "teams", "id"), table("V1", "jobs", "id")),
            List.of(link("jobs", "Users", "SQL"), link("User", "Team", "JPA")));

        assertThat(merged.entities()).extracting(e -> e.componentId() + " " + e.name() + " " + e.fields().size())
            .containsExactly("User users 2", "Team teams 2", "V1 jobs 1");
        assertThat(merged.relationships()).extracting(r -> r.sourceId() + " -> " + r.targetId())
            .containsExactly("jobs -> User", "User -> Team");
    }

    private static DataEntity table(String id, String name, String... fields) {
        return new DataEntity(id, name, "table",
            Stream.of(fields).map(field -> new DataEntity.Field(field, "INT", false, null)).toList(), "id", null);
    }

    private static Relationship link(String source, String target, String technology) {
        return new Relationship(source, target, RelationshipType.DEPENDS_ON, null, technology);
    }

    @Test
    void merge_withKeysInSql_leavesOutTheSameLinkInCode() {
        TableMerger merged = TableMerger.merge(
            List.of(table("User", "users", "id"), table("Order", "orders", "id"), table("Team", "teams", "id")),
            List.of(table("V1", "users", "id"), table("V1", "orders", "id")),
            List.of(link("orders", "users", "SQL"), link("User", "Order", "JPA"), link("Order", "User", "JPA"), link("User", "Team", "JPA")));

        assertThat(merged.relationships()).extracting(r -> r.sourceId() + " -> " + r.targetId() + " " + r.technology())
            .containsExactly("Order -> User SQL", "User -> Team JPA");
    }
}
