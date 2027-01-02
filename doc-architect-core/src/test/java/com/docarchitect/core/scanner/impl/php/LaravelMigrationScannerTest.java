package com.docarchitect.core.scanner.impl.php;

import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.ScannerTestBase;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Functional tests for {@link LaravelMigrationScanner}.
 */
class LaravelMigrationScannerTest extends ScannerTestBase {

    private final LaravelMigrationScanner scanner = new LaravelMigrationScanner();

    private void migration(String name, String body) throws IOException {
        createFile("database/migrations/" + name + ".php", """
            <?php
            return new class extends Migration
            {
                public function up(): void
                {
            %s
                }

                public function down(): void
                {
                    Schema::dropIfExists('users');
                    Schema::dropIfExists('orders');
                }
            };
            """.formatted(body));
    }

    private static DataEntity table(ScanResult result, String name) {
        return result.dataEntities().stream().filter(entity -> entity.name().equals(name)).findFirst().orElseThrow();
    }

    @Test
    void scan_withCreatedTables_findsColumnsAndKeys() throws IOException {
        createFile("app/Models/Person.php", "<?php\nclass Person extends Model { protected $table = 'users'; }");
        migration("2025_01_01_create_users", """
            Schema::create('users', function (Blueprint $table) {
                $table->id()->comment('a key; with "(" in the text');
                $table->string('name', 100);
                $table->rememberToken();
                $table->nullableMorphs('owner');
                $table->timestamps();
                $table->softDeletes();
                $table->unique(['name']);
            });
            """);
        migration("2025_01_02_create_orders", """
            Schema::create('orders', function (Blueprint $table) {
                $table->uuid()->primary();
                $table->foreignId('user_id')->constrained()->cascadeOnDelete();
                $table->foreignIdFor(Person::class, 'seller_id')->nullable()->constrained();
                $table->foreignId('parent')->nullable()->constrained('orders', 'uuid');
                $table->unsignedBigInteger('approver');
                $table->foreign('approver')->references('id')->on('users');
                $table->foreignId('loose_id');
            });
            """);

        ScanResult result = scanner.scan(context);

        assertThat(table(result, "users").fields()).extracting(DataEntity.Field::name).containsExactly(
            "id", "name", "remember_token", "owner_type", "owner_id", "created_at", "updated_at", "deleted_at");
        assertThat(table(result, "users").primaryKey()).isEqualTo("id");
        assertThat(table(result, "orders").fields()).filteredOn(DataEntity.Field::nullable).extracting(DataEntity.Field::name)
            .containsExactly("seller_id", "parent");
        assertThat(result.relationships()).extracting(Relationship::description).containsExactlyInAnyOrder(
            "Foreign key: orders.user_id -> users.id", "Foreign key: orders.seller_id -> users.id",
            "Foreign key: orders.parent -> orders.uuid", "Foreign key: orders.approver -> users.id");
    }

    @Test
    void scan_withLaterChanges_appliesThemInOrder() throws IOException {
        migration("2025_01_01_a", """
            Schema::create('users', function (Blueprint $table) { $table->id(); $table->string('mail'); $table->string('old'); $table->timestamps(); });
            Schema::create('drafts', function (Blueprint $table) { $table->id(); });
            Schema::connection('logs')->create('events', function (Blueprint $table) { $table->bigIncrements('event_id'); });
            """);
        migration("2025_01_02_b", """
            Schema::table('users', function (Blueprint $table) {
                $table->renameColumn('mail', 'email');
                $table->dropColumn(['old']);
                $table->dropTimestamps();
                $table->string('email')->nullable()->change();
                $table->boolean('is_active')->default(true);
            });
            Schema::rename('events', 'log_events');
            Schema::drop('drafts');
            """);

        ScanResult result = scanner.scan(context);

        assertThat(result.dataEntities()).extracting(DataEntity::name).containsExactlyInAnyOrder("users", "log_events");
        assertThat(table(result, "users").fields()).extracting(DataEntity.Field::name)
            .containsExactlyInAnyOrder("id", "email", "is_active");
    }

    @Test
    void scan_withoutMigrations_findsNothing() throws IOException {
        createFile("app/Http/Kernel.php", "<?php\nclass Kernel extends HttpKernel {}");

        assertThat(scanner.scan(context).dataEntities()).isEmpty();
        assertThat(scanner.getId()).isEqualTo("laravel-migration");
    }
}
