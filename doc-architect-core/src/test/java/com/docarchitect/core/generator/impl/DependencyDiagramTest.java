package com.docarchitect.core.generator.impl;

import com.docarchitect.core.model.ArchitectureModel;
import com.docarchitect.core.model.Component;
import com.docarchitect.core.model.ComponentType;
import com.docarchitect.core.model.Dependency;
import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.model.RelationshipType;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class DependencyDiagramTest {

    private static String diagram(int components, List<Relationship> relationships, List<Dependency> dependencies) {
        List<Component> all = IntStream.range(0, components).mapToObj(i ->
            new Component("c" + i, "Component " + i, ComponentType.MODULE, null, null, null, null)).toList();
        return DependencyDiagram.create(new ArchitectureModel("Shop", "1.0", List.of(), all, dependencies,
            relationships, List.of(), List.of(), List.of(), null, null));
    }

    private static Dependency uses(String component, String group, String artifact) {
        return new Dependency(component, group, artifact, "1.0", null, true);
    }

    private static List<Relationship> chain(int count, String suffix) {
        return IntStream.range(0, count).mapToObj(i -> new Relationship("c" + i + suffix, "c" + (i + 1) + suffix,
            RelationshipType.DEPENDS_ON, null, null)).toList();
    }

    private static long edges(String diagram) {
        return diagram.lines().filter(line -> line.contains(" --> ") || line.contains(" -.-> ")).count();
    }

    @Test
    void create_withSmallModel_showsEachEdgeOnceWithoutNote() {
        String diagram = diagram(2, chain(1, ""), List.of(uses("c0", "pypi", "click"), uses("c0", "pypi", "click")));

        assertThat(diagram).contains("c0[\"Component 0\"]", "lib_pypi_click[\"click\"]", "c0 --> lib_pypi_click", "c0 -.-> c1")
            .doesNotContain("too large");
        assertThat(edges(diagram)).isEqualTo(2);
    }

    @Test
    void create_withSameNameInTwoGroups_keepsLibrariesApart() {
        String diagram = diagram(1, List.of(), List.of(uses("c0", "npm", "react"), uses("c0", "@types", "react")));

        assertThat(diagram).contains("[\"npm/react\"]", "[\"@types/react\"]");
        assertThat(edges(diagram)).isEqualTo(2);
    }

    @Test
    void create_withTooManyLibraries_showsRelationshipsAndMostUsedLibraries() {
        List<Dependency> dependencies = new ArrayList<>();
        IntStream.range(0, 500).forEach(i -> dependencies.add(uses("c0", "npm", "single" + i)));
        IntStream.range(0, 10).forEach(i -> dependencies.add(uses("c" + i, "npm", "shared")));

        String diagram = diagram(10, chain(9, ""), dependencies);

        assertThat(diagram).contains("[\"shared\"]", "c8 -.-> c9", "It shows 132 of 501 libraries (the most used ones). ");
        assertThat(edges(diagram)).isEqualTo(150);
    }

    @Test
    void create_withTooManyRelationships_leavesOutLibrariesAndSomeRelationships() {
        String diagram = diagram(701, chain(700, ""), List.of(uses("c0", "npm", "react")));

        assertThat(diagram).contains("0 of 1 libraries", "400 of 700 relationships between components");
        assertThat(edges(diagram)).isEqualTo(400);
    }

    @Test
    void create_withTooMuchText_staysWithinMermaidsLimit() {
        String diagram = diagram(900, chain(300, "x".repeat(200)), List.of());

        assertThat(diagram.length()).isBetween(30_000, 50_000);
        assertThat(diagram).contains("of 300 relationships between components", "0 of 900 components");
    }
}
