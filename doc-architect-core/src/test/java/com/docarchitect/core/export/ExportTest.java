package com.docarchitect.core.export;

import com.docarchitect.core.model.ApiEndpoint;
import com.docarchitect.core.model.ApiType;
import com.docarchitect.core.model.ArchitectureModel;
import com.docarchitect.core.model.Component;
import com.docarchitect.core.model.ComponentType;
import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.model.MessageFlow;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ExportTest {

    @TempDir
    private Path tempDir;

    private static final Component A = new Component("a", "Users", ComponentType.SERVICE, null, "Spring", ".", Map.of("z", "1", "b", "2"));
    private static final Component B = new Component("b", "Orders", ComponentType.SERVICE, null, null, null, null);

    private static ApiEndpoint rest(String method, String path, String request, String response) {
        return new ApiEndpoint("a", ApiType.REST, path, method, "summary", request, response, null);
    }

    private static ArchitectureModel model(List<Component> components, List<ApiEndpoint> endpoints) {
        return new ArchitectureModel("Shop", "2.0", List.of("main"), components, List.of(), List.of(), endpoints,
            List.of(new MessageFlow("a", null, "orders", "Order", null, "kafka")),
            List.of(new DataEntity("a", "users", "table", List.of(new DataEntity.Field("id", "Long", false, null)), "id", null)),
            null, null);
    }

    @Test
    void modelJson_roundTrip_keepsModel() throws IOException {
        ArchitectureModel model = model(List.of(A, B), List.of(rest("GET", "/users/{id}", null, "User")));
        Path file = Files.writeString(tempDir.resolve("model.json"), ModelJson.write(model));

        ArchitectureModel read = ModelJson.read(file);

        assertThat(read.components()).isEqualTo(model.components());
        assertThat(read.apiEndpoints()).isEqualTo(model.apiEndpoints());
        assertThat(read.messageFlows()).isEqualTo(model.messageFlows());
        assertThat(read.dataEntities()).isEqualTo(model.dataEntities());
        assertThat(read.projectName()).isEqualTo("Shop");
    }

    @Test
    void modelJson_withDifferentOrder_isIdentical() {
        assertThat(ModelJson.write(model(List.of(A, B), List.of()))).isEqualTo(ModelJson.write(model(List.of(B, A), List.of())));
    }

    @Test
    void openApi_describesRestEndpoints() throws IOException {
        ArchitectureModel model = model(List.of(A), List.of(
            rest("GET", "/users/{id}", "PathVariable:id:Long", "User"),
            rest("PUT", "/users/{id}", "PathVariable:id:Long, RequestBody:user:User", null),
            rest("POST", "users/<int:user_id>/roles", "Role", null),
            rest("PATCH", "/users/{id}", "Path: id: int; Body: change: Map<String, Change>", null),
            rest("DELETE", "/users/{id}", "PathVariable:id:Long", null),
            rest("GET", "/items/:item", null, null),
            new ApiEndpoint("a", ApiType.GRAPHQL_QUERY, "users", null, null, null, null, null)
        ));

        JsonNode api = new ObjectMapper().readTree(OpenApiExporter.export(model, true));

        assertThat(api.at("/openapi").asText()).isEqualTo("3.0.3");
        assertThat(api.at("/info/title").asText()).isEqualTo("Shop");
        assertThat(api.path("paths").size()).isEqualTo(3);
        JsonNode user = api.path("paths").path("/users/{id}");
        assertThat(user.at("/get/parameters/0/name").asText()).isEqualTo("id");
        assertThat(user.at("/get/tags/0").asText()).isEqualTo("Users");
        assertThat(user.path("get").has("requestBody")).isFalse();
        assertThat(user.at("/get/responses/default/content/application~1json/schema/title").asText()).isEqualTo("User");
        assertThat(user.at("/put/requestBody/content/application~1json/schema/title").asText()).isEqualTo("User");
        assertThat(api.path("paths").path("/users/{user_id}/roles").at("/post/requestBody/content/application~1json/schema/title").asText())
            .isEqualTo("Role");
        assertThat(user.at("/patch/requestBody/content/application~1json/schema/title").asText()).isEqualTo("Map<String, Change>");
        assertThat(api.path("paths").has("/items/{item}")).isTrue();
        assertThat(new ObjectMapper(new YAMLFactory()).readTree(OpenApiExporter.export(model, false))).isEqualTo(api);
    }
}
