package com.docarchitect.core.scanner.impl.ruby;

import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.ScannerTestBase;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests for the Rails schema scanners.
 */
class RailsSchemaScannerTest extends ScannerTestBase {

    private static List<String> routes(ScanResult result) {
        return result.apiEndpoints().stream().map(endpoint -> endpoint.method() + " " + endpoint.path()).toList();
    }

    private static List<String> tables(ScanResult result) {
        return result.dataEntities().stream().map(table -> table.name() + " [" + table.primaryKey() + "] "
            + String.join(", ", table.fields().stream()
                .map(field -> field.name() + ":" + field.dataType() + (field.nullable() ? "?" : "")).toList())).toList();
    }

    private static List<String> keys(ScanResult result) {
        return result.relationships().stream().map(Relationship::description).toList();
    }

    @Test
    void scan_withSchemaAndModels_returnsTablesAndAssociations() throws IOException {
        createFile("db/schema.rb", """
            ActiveRecord::Schema[7.1].define(version: 1) do
              create_table "accounts", id: :uuid, force: :cascade do |t|
                t.string "name", null: false
                t.index ["name"], name: "index_accounts_on_name"
              end
              create_table "inbox_members", id: false do |t|
                t.bigint "account_id", null: false
                t.bigint "creator_id"
              end
              create_table "people", primary_key: "code" do |t|
              end
              add_foreign_key "inbox_members", "accounts", on_delete: :cascade
            end
            """);
        createFile("app/models/person.rb", "class Person < ApplicationRecord\n  self.table_name = 'people'\nend");
        createFile("app/models/inbox_member.rb", """
            class InboxMember < ApplicationRecord
              belongs_to :account
              belongs_to :creator, class_name: 'Person', optional: true
              belongs_to :owner, polymorphic: true
            end
            """);

        ScanResult result = new RailsSchemaScanner().scan(context);

        assertThat(tables(result)).containsExactly("accounts [id] id:uuid, name:string",
            "inbox_members [null] account_id:bigint, creator_id:bigint?", "people [code] ");
        assertThat(keys(result)).containsExactly("Foreign key: inbox_members.account_id -> accounts",
            "Foreign key: inbox_members.creator_id -> people");
        assertThat(routes(result)).isEmpty();
    }
}
