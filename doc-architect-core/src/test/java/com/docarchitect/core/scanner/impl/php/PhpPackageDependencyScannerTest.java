package com.docarchitect.core.scanner.impl.php;

import com.docarchitect.core.scanner.ScannerTestBase;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests for {@link PhpPackageDependencyScanner}.
 */
class PhpPackageDependencyScannerTest extends ScannerTestBase {

    private final PhpPackageDependencyScanner scanner = new PhpPackageDependencyScanner();

    private List<String> dependencies() {
        return scanner.scan(context).relationships().stream().map(relationship ->
            relationship.sourceId() + " > " + relationship.targetId() + " (" + relationship.description() + ")").toList();
    }

    @Test
    void scan_withAllFormsOfImports_findsDirectories() throws IOException {
        createFile("composer.json", "{}");
        createFile("app/Models/Order.php", """
            <?php
            namespace App\\Models;

            use App\\Services\\{Pricing, Tax as Vat};
            use Illuminate\\Support\\Collection;
            // use App\\Http\\Controllers\\OldController;

            final class Order {
                use HasPrice;
            }
            """);
        createFile("app/Models/Item.php", "<?php\nnamespace App\\Models;\nuse App\\Services\\Tax;\nreadonly class Item {}\n");
        createFile("app/Services/Pricing.php", "<?php\nnamespace App\\Services;\nuse App\\Models\\Order as Base;\nclass Pricing {}\n");
        createFile("app/Services/Tax.php", "<?php\nnamespace App\\Services;\ninterface Tax {}\n");
        createFile("app/Http/OrderController.php", """
            <?php
            namespace App\\Http;
            class OrderController { function show() { return \\App\\Models\\Order::find('\\App\\Services\\Tax'); } }
            """);
        createFile("vendor/x/Y.php", "<?php\nnamespace X;\nuse App\\Models\\Order;\nclass Y {}\n");

        assertThat(scanner.appliesTo(context)).isTrue();
        assertThat(dependencies()).containsExactly(
            "app/Http > app/Models (1 file: app/Http/OrderController.php)",
            "app/Models > app/Services (2 files: app/Models/Item.php, app/Models/Order.php)",
            "app/Services > app/Models (1 file: app/Services/Pricing.php)");
    }

    @Test
    void scan_withLocalPackages_usesTheirModules() throws IOException {
        createFile("composer.json", "{}");
        createFile("packages/crm/composer.json", "{}");
        createFile("packages/crm/src/Client.php", "<?php\nnamespace Crm;\nclass Client {}\n");
        createFile("app/Jobs/Sync.php", "<?php\nnamespace App\\Jobs;\nuse Crm\\Client;\nclass Sync {}\n");

        assertThat(dependencies()).containsExactly("app/Jobs > packages/crm:src (1 file: app/Jobs/Sync.php)");
    }
}
