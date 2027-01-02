package com.docarchitect.core.util;

import com.docarchitect.core.model.Component;
import com.docarchitect.core.model.ComponentType;
import com.docarchitect.core.model.Dependency;
import com.docarchitect.core.model.LibraryUse;
import com.docarchitect.core.scanner.ScanContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class LibraryUsesTest {

    @TempDir
    private Path directory;
    private final List<Component> components = new ArrayList<>();
    private final List<Dependency> dependencies = new ArrayList<>();

    private void file(String path, String content) throws IOException {
        Files.createDirectories(directory.resolve(path).getParent());
        Files.writeString(directory.resolve(path), content);
    }

    private void library(String component, String technology, String group, String artifact) {
        if (components.stream().noneMatch(known -> known.id().equals(component))) {
            components.add(new Component(component, component, ComponentType.SERVICE, null, technology, component, Map.of()));
        }
        dependencies.add(new Dependency(component, group, artifact, "1", "compile", true));
    }

    private LibraryUse use(String library) {
        ScanContext context = new ScanContext(directory, List.of(directory), Map.of(), Map.of(), Map.of());
        return LibraryUses.find(context, components, dependencies).stream().filter(use -> use.library().equals(library)).findFirst().orElseThrow();
    }

    @Test
    void find_javascript_showsTheLineAndTheFiles() throws IOException {
        file("web/package.json", "{\n\"dependencies\": {\n\"@stripe/stripe-js\": \"1\",\n\"axios\": \"1\",\n\"axios-retry\": \"1\"}}");
        file("web/src/pay.ts", "import { loadStripe } from '@stripe/stripe-js/pure';\nconst a = require(\"axios\");\n");
        library("web", "npm", "@stripe", "stripe-js");
        library("web", "npm", "npm", "axios");
        library("web", "npm", "npm", "axios-retry");

        assertThat(use("@stripe/stripe-js")).isEqualTo(new LibraryUse("@stripe/stripe-js", "1", "web", "web/package.json", 3, 1, List.of("web/src/pay.ts:1")));
        assertThat(use("axios").examples()).containsExactly("web/src/pay.ts:2");
        assertThat(use("axios-retry").files()).isZero();
        assertThat(use("axios-retry").line()).isEqualTo(5);
    }

    @Test
    void find_otherLanguages_usesTheirNames() throws IOException {
        file("py/requirements.txt", "# PyYAML\nPyYAML==6\ngoogle-cloud-storage==2\n");
        file("py/app.py", "import yaml\nfrom google.cloud import storage\nfrom google.cloud.storage import Client\n");
        library("py", "Python", "pypi", "PyYAML");
        library("py", "Python", "pypi", "google-cloud-storage");
        file("jv/pom.xml", "<project>\n<artifactId>spring-boot-starter-data-jpa</artifactId>\n<artifactId>spring-kafka</artifactId></project>");
        file("jv/A.java", "import jakarta.persistence.Entity;\n");
        library("jv", "maven", "org.springframework.boot", "spring-boot-starter-data-jpa");
        library("jv", "maven", "org.springframework.kafka", "spring-kafka");
        file("cs/A.csproj", "<Project>\n<PackageReference Include=\"Dapper\" />\n</Project>");
        file("cs/A.cs", "using System;\nusing Dapper;\n");
        library("cs", ".NET", "nuget", "Dapper");
        file("go/go.mod", "module x\nrequire github.com/gin-gonic/gin v1\n");
        file("go/main.go", "import (\n\t\"fmt\"\n\t\"github.com/gin-gonic/gin/binding\"\n)\n");
        library("go", "go", "github.com/gin-gonic", "gin");
        file("rb/Gemfile", "gem 'stripe'\n");
        file("rb/pay.rb", "Stripe::Charge.create\n");
        library("rb", "ruby", "rubygems", "stripe");
        file("php/composer.json", "{\"require\": {\n\"guzzlehttp/guzzle\": \"7\"}}");
        file("php/A.php", "<?php\nuse GuzzleHttp\\Client;\n");
        library("php", "composer", "guzzlehttp", "guzzle");
        file("rs/Cargo.toml", "[dependencies]\nactix-web = \"4\"\n");
        file("rs/src/main.rs", "use actix_web::App;\n");
        library("rs", "rust", "crates.io", "actix-web");
        file("ex/mix.exs", "{:jason, \"1\"}\n");
        file("ex/lib/a.ex", "Jason.decode(x)\n");
        library("ex", "elixir", "hex.pm", "jason");

        assertThat(use("PyYAML")).satisfies(use -> {
            assertThat(use.line()).isEqualTo(2);
            assertThat(use.examples()).containsExactly("py/app.py:1");
        });
        assertThat(use("google-cloud-storage").examples()).containsExactly("py/app.py:3");
        assertThat(use("org.springframework.boot:spring-boot-starter-data-jpa").examples()).containsExactly("jv/A.java:1");
        assertThat(use("org.springframework.kafka:spring-kafka").files()).isZero();
        assertThat(use("Dapper").examples()).containsExactly("cs/A.cs:2");
        assertThat(use("github.com/gin-gonic/gin").examples()).containsExactly("go/main.go:3");
        assertThat(use("stripe").examples()).containsExactly("rb/pay.rb:1");
        assertThat(use("guzzlehttp/guzzle").examples()).containsExactly("php/A.php:2");
        assertThat(use("actix-web").examples()).containsExactly("rs/src/main.rs:1");
        assertThat(use("jason").examples()).containsExactly("ex/lib/a.ex:1");
    }

    @Test
    void find_packageInAWorkspace_usesItsNameAndTheDirectoryAbove() throws IOException {
        file("package.json", "{\"dependencies\": {\"lodash\": \"4\"}}");
        file("packages/ui/package.json", "{\"name\": \"@shop/ui\",\n\"dependencies\": {\"clsx\": \"2\"}}");
        file("packages/ui/a.ts", "import clsx from 'clsx';\nimport map from 'lodash/map';\n");
        components.add(new Component("root", "root", ComponentType.SERVICE, null, "npm", ".", Map.of()));
        dependencies.add(new Dependency("root", "npm", "lodash", "4", "compile", true));
        dependencies.add(new Dependency("@shop/ui", "npm", "clsx", "2", "compile", true));

        assertThat(use("clsx").declaredIn()).isEqualTo("packages/ui/package.json");
        assertThat(use("lodash").examples()).containsExactly("packages/ui/a.ts:2");
    }
}
