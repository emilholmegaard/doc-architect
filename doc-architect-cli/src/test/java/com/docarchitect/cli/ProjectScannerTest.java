package com.docarchitect.cli;

import com.docarchitect.core.model.ArchitectureModel;
import com.docarchitect.core.model.DataEntity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Checks how the results of several scanners are put together.
 */
class ProjectScannerTest {

    @TempDir
    private Path project;

    private void file(String path, String content) throws IOException {
        Path file = project.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private ArchitectureModel scan() throws IOException {
        ProjectScanner scanner = new ProjectScanner(project, new PrintStream(OutputStream.nullOutputStream()));
        return scanner.scan(scanner.loadConfig(null));
    }

    @Test
    void scan_withServiceAndTableOfTheSameName_keepsTheTableInItsForeignKey() throws IOException {
        file("contacts/pyproject.toml", "[project]\nname = \"contacts\"\nversion = \"1.0\"\ndependencies = [\"flask\"]\n");
        file("contacts/contacts.py", "from flask import Flask\napp = Flask(__name__)\n");
        file("db/1_schema.sql", """
            CREATE TABLE users (id INT PRIMARY KEY);
            CREATE TABLE contacts (id INT PRIMARY KEY, user_id INT REFERENCES users(id));
            """);

        ArchitectureModel model = scan();

        assertThat(model.components()).extracting(component -> component.name()).contains("contacts");
        assertThat(model.relationships()).filteredOn(link -> "SQL".equals(link.technology()))
            .extracting(link -> link.sourceId() + " -> " + link.targetId()).containsExactly("contacts -> users");
    }

    @Test
    void scan_withLaravelMigrationAndModel_mergesThem() throws IOException {
        file("composer.json", "{\"name\": \"shop/web\", \"require\": {\"laravel/framework\": \"^12\"}}");
        file("app/Models/User.php", """
            <?php
            namespace App\\Models;
            class User extends Model
            {
                public function orders(): HasMany { return $this->hasMany(Order::class); }
            }
            """);
        file("app/Models/Order.php", "<?php\nnamespace App\\Models;\nclass Order extends Model {}\n");
        file("database/migrations/1_shop.php", """
            <?php
            Schema::create('users', function (Blueprint $table) { $table->id(); $table->string('name'); });
            Schema::create('orders', function (Blueprint $table) { $table->id(); $table->foreignId('user_id')->constrained(); });
            """);

        ArchitectureModel model = scan();

        assertThat(model.dataEntities()).extracting(table -> table.name() + " " + table.fields().size())
            .containsExactlyInAnyOrder("users 2", "orders 2");
        Map<String, String> tables = model.dataEntities().stream()
            .collect(Collectors.toMap(DataEntity::componentId, DataEntity::name));
        assertThat(model.relationships()).filteredOn(link -> tables.containsKey(link.sourceId()) && tables.containsKey(link.targetId()))
            .extracting(link -> tables.get(link.sourceId()) + " -> " + tables.get(link.targetId()) + " " + link.technology())
            .containsExactly("orders -> users SQL");
    }
}
