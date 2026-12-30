package com.docarchitect.core.scanner;

import com.docarchitect.core.model.Component;
import com.docarchitect.core.model.ComponentType;
import com.docarchitect.core.model.Dependency;
import com.docarchitect.core.model.Relationship;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class InternalDependenciesTest {

    private static final InternalDependencies INTERNAL = new InternalDependencies(List.of(
        component("core", "shop-core", "maven", Map.of("groupId", "shop")),
        component("events", "events", "go", Map.of("modulePath", "github.com/shop/events")),
        component("ui", "@shop/ui", "npm", Map.of()),
        component("web", "web", "npm", Map.of())));

    private static Component component(String id, String name, String technology, Map<String, String> metadata) {
        return new Component(id, name, ComponentType.LIBRARY, null, technology, null, metadata);
    }

    private static Dependency dependency(String source, String group, String artifact) {
        return new Dependency(source, group, artifact, "1", "compile", true);
    }

    @Test
    void find_withSiblingModule_returnsRelationship() {
        assertThat(INTERNAL.find(dependency("app", "shop", "shop-core"))).map(Relationship::targetId).contains("core");
        assertThat(INTERNAL.find(dependency("app", "github.com/shop", "events"))).map(Relationship::targetId).contains("events");
        assertThat(INTERNAL.find(dependency("app", "@shop", "ui"))).map(Relationship::targetId).contains("ui");
        assertThat(INTERNAL.find(dependency("app", "npm", "web"))).map(Relationship::targetId).contains("web");
    }

    @Test
    void find_withExternalLibraryOrItself_returnsEmpty() {
        assertThat(INTERNAL.find(dependency("app", "org.other", "shop-core"))).isEmpty();
        assertThat(INTERNAL.find(dependency("core", "shop", "shop-core"))).isEmpty();
    }
}
