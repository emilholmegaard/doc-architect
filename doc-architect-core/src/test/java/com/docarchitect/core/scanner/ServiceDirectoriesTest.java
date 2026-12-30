package com.docarchitect.core.scanner;

import com.docarchitect.core.model.Component;
import com.docarchitect.core.model.ComponentType;
import com.docarchitect.core.model.MessageFlow;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class ServiceDirectoriesTest {

    @TempDir
    private Path project;

    private static Component component(String name, String directory, Map<String, String> metadata) {
        return new Component(name, name, ComponentType.SERVICE, null, null, directory, metadata);
    }

    private List<String> services(Map<Path, String> repositories, List<Component> components, String... files) {
        return new ServiceDirectories(project, repositories, components).addServices(Stream.of(files)
            .map(file -> new MessageFlow("sender", null, "topic", null, null, "kafka").foundIn(file)).toList())
            .stream().map(flow -> flow.publishedIn().service()).toList();
    }

    private void createFile(String path) throws IOException {
        Files.createDirectories(project.resolve(path).getParent());
        Files.writeString(project.resolve(path), "");
    }

    @Test
    void addServices_usesClosestBuildFileAndItsComponent() throws IOException {
        createFile("orders/pom.xml");
        createFile("orders/src/shop/A.java");
        createFile("mail/Mail.csproj");
        createFile("mail/B.cs");
        createFile("tools/c.py");

        assertThat(services(Map.of(project, "shop"),
            List.of(component("order-service", "orders", null), component("A", "orders/src/shop", Map.of("fullyQualifiedName", "shop.A"))),
            "orders/src/shop/A.java", "mail/B.cs", "tools/c.py"))
            .containsExactly("order-service", "mail", "shop");
    }

    @Test
    void addServices_separatesServicesWithTheSameNameAndRepositoriesOutsideTheProject() throws IOException {
        createFile("a/api/go.mod");
        createFile("b/api/go.mod");
        Path sibling = Files.createDirectories(project.resolve("sibling"));
        project = Files.createDirectories(project.resolve("main"));

        assertThat(services(Map.of(sibling, "billing"), List.of(), "../a/api/x.go", "../b/api/x.go", "../sibling/x.py"))
            .containsExactly("api (../a/api)", "api (../b/api)", "billing");
    }
}
