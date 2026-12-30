package com.docarchitect.core.scanner;

import com.docarchitect.core.model.Component;
import com.docarchitect.core.model.ComponentType;
import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.model.Dependency;
import com.docarchitect.core.model.MessageFlow;
import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.model.RelationshipType;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ComponentReferencesTest {

    private static Component component(String id, String name, String className) {
        return new Component(id, name, ComponentType.SERVICE, null, null, null,
            className == null ? Map.of() : Map.of("fullyQualifiedName", className));
    }

    private final ComponentReferences references = new ComponentReferences(List.of(
        component("1", "order-service", null),
        component("2", "OrderController", "shop.OrderController"),
        component("3", "Mapper", "a.Mapper"),
        component("4", "Mapper", "b.Mapper")
    ));

    @Test
    void resolve_withNameOrClassName_returnsComponentId() {
        assertThat(references.resolve("order-service")).isEqualTo("1");
        assertThat(references.resolve("shop.OrderController")).isEqualTo("2");
        assertThat(references.resolve("4")).isEqualTo("4");
    }

    @Test
    void resolve_withGoModulePath_returnsComponentId() {
        Component module = new Component("9", "svc", ComponentType.SERVICE, null, "go", null, Map.of("modulePath", "example.com/svc"));

        assertThat(new ComponentReferences(List.of(module)).resolve("example.com/svc")).isEqualTo("9");
    }

    @Test
    void resolve_withUnknownOrAmbiguousName_keepsReference() {
        assertThat(references.resolve("Mapper")).isEqualTo("Mapper");
        assertThat(references.resolve("b.Mapper")).isEqualTo("4");
        assertThat(references.resolve("other")).isEqualTo("other");
        assertThat(references.resolve(null)).isNull();
    }

    @Test
    void link_replacesReferencesInFindings() {
        assertThat(references.link(new Dependency("order-service", "g", "a", "1", "compile", true)).sourceComponentId())
            .isEqualTo("1");
        assertThat(references.link(new DataEntity("order-service", "orders", "table", List.of(), "id", null)).componentId())
            .isEqualTo("1");
        assertThat(references.link(new MessageFlow(null, "shop.OrderController", "t", null, null, "kafka")).subscriberComponentId())
            .isEqualTo("2");
        assertThat(references.link(new Relationship("a.Mapper", "b.Mapper", RelationshipType.USES, null, null)).targetId())
            .isEqualTo("4");
    }
}
