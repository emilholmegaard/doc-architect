package com.docarchitect.core.diff;

import com.docarchitect.core.diff.ModelChange.Kind;
import com.docarchitect.core.model.ApiEndpoint;
import com.docarchitect.core.model.ApiType;
import com.docarchitect.core.model.ArchitectureModel;
import com.docarchitect.core.model.Component;
import com.docarchitect.core.model.ComponentType;
import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.model.DataEntity.Field;
import com.docarchitect.core.model.Dependency;
import com.docarchitect.core.model.MessageFlow;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class ModelDiffTest {

    private static ArchitectureModel model(String response, List<Field> fields, String version, List<MessageFlow> flows) {
        return new ArchitectureModel("Shop", "1", List.of(),
            List.of(new Component("a", "Users", ComponentType.SERVICE, null, "Spring", null, null)),
            List.of(new Dependency("a", "org", "lib", version, "compile", true)), List.of(),
            List.of(new ApiEndpoint("a", ApiType.REST, "/users", "GET", null, null, response, null)),
            flows, List.of(new DataEntity("a", "users", "table", fields, "id", null)), null, null);
    }

    private static final ArchitectureModel BASE = model("User",
        List.of(new Field("id", "Long", false, null), new Field("name", "String", true, null)), "1.0",
        List.of(new MessageFlow("a", null, "orders", "Order", null, "kafka")));

    @Test
    void compare_withSameModel_findsNothing() {
        assertThat(ModelDiff.compare(BASE, BASE)).isEmpty();
        assertThat(DiffReport.toMarkdown(List.of())).contains("No changes");
    }

    @Test
    void compare_withChangedModel_separatesBreakingChanges() {
        ArchitectureModel current = model("List<User>",
            List.of(new Field("id", "String", false, null), new Field("email", "String", true, null)), "2.0", List.of());

        List<ModelChange> changes = ModelDiff.compare(BASE, current);

        assertThat(changes).extracting(ModelChange::kind, ModelChange::category, ModelChange::breaking)
            .containsExactlyInAnyOrder(
                tuple(Kind.CHANGED, "API endpoint", true),
                tuple(Kind.CHANGED, "Data entity", true),
                tuple(Kind.REMOVED, "Message flow", true),
                tuple(Kind.CHANGED, "Dependency", false));
        assertThat(DiffReport.toMarkdown(changes))
            .contains("4 changes, 3 breaking.", "GET /users (Users)", "removed field name", "added field email",
                "type of id: Long → String", "List&lt;User>", "version: 1.0 → 2.0");
    }

    @Test
    void compare_withRemovedComponent_isBreakingAndAddedIsNot() {
        ArchitectureModel empty = new ArchitectureModel("Shop", "1", null, null, null, null, null, null, null, null, null);

        assertThat(ModelDiff.compare(BASE, empty)).filteredOn(ModelChange::breaking)
            .extracting(ModelChange::category)
            .containsExactlyInAnyOrder("Component", "API endpoint", "Data entity", "Message flow");
        assertThat(ModelDiff.compare(empty, BASE)).isNotEmpty().noneMatch(ModelChange::breaking);
    }
}
