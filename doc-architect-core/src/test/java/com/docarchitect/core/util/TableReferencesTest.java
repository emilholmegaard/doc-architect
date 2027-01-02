package com.docarchitect.core.util;

import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.model.RelationshipType;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TableReferencesTest {

    private static DataEntity entity(String id, String name) {
        return new DataEntity(id, name, "table", List.of(), null, null);
    }

    private static Relationship link(String source, String target) {
        return new Relationship(source, target, RelationshipType.DEPENDS_ON, null, null);
    }

    @Test
    void resolve_withSameNameInTwoServices_takesTheNearest() {
        TableReferences references = new TableReferences(List.of(entity("shop.orders.Order", "orders"), entity("shop.orders.Item", "item"),
            entity("shop.cart.Item", "item"), entity("teams", "teams")));

        assertThat(references.resolve(link("shop.orders.Order", "Item")).targetId()).isEqualTo("shop.orders.Item");
        assertThat(references.resolve(link("shop.orders.Order", "teams")).targetId()).isEqualTo("teams");
    }

    @Test
    void resolve_withOtherRelationships_keepsThem() {
        TableReferences references = new TableReferences(List.of(entity("a.Order", "orders")));

        assertThat(references.resolve(link("web", "Order"))).isEqualTo(link("web", "Order"));
        assertThat(references.resolve(link("a.Order", "Unknown"))).isEqualTo(link("a.Order", "Unknown"));
    }
}
