package com.docarchitect.core.renderer;

import com.docarchitect.core.generator.DiagramGenerator;
import com.docarchitect.core.generator.DiagramType;
import com.docarchitect.core.generator.GeneratedDiagram;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.ServiceLoader;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OutputLayoutTest {

    private static final GeneratedDiagram DIAGRAM = new GeneratedDiagram("er-diagram", "x", "md");

    @ParameterizedTest
    @EnumSource(OutputLayout.class)
    void resolve_forAllGenerators_givesUniquePaths(OutputLayout layout) {
        List<String> paths = new ArrayList<>();
        for (DiagramGenerator generator : ServiceLoader.load(DiagramGenerator.class)) {
            for (DiagramType type : generator.getSupportedDiagramTypes()) {
                paths.add(layout.resolve(generator.getId(), type, DIAGRAM));
            }
        }
        assertThat(paths).isNotEmpty().doesNotHaveDuplicates();
    }

    @Test
    void resolve_groupsByTopicUnlessFlat() {
        assertThat(OutputLayout.HIERARCHICAL.resolve("mermaid", DiagramType.ER_DIAGRAM, DIAGRAM)).isEqualTo("data/er-diagram.md");
        assertThat(OutputLayout.FLAT.resolve("mermaid", DiagramType.ER_DIAGRAM, DIAGRAM)).isEqualTo("er-diagram.md");
        assertThat(OutputLayout.HIERARCHICAL.resolve("custom", DiagramType.ER_DIAGRAM, DIAGRAM)).isEqualTo("data/custom-er-diagram.md");
    }

    @Test
    void fromName_readsConfiguredValue() {
        assertThat(OutputLayout.fromName(null)).isEqualTo(OutputLayout.HIERARCHICAL);
        assertThat(OutputLayout.fromName("flat")).isEqualTo(OutputLayout.FLAT);
        assertThatThrownBy(() -> OutputLayout.fromName("other")).isInstanceOf(IllegalArgumentException.class);
    }
}
