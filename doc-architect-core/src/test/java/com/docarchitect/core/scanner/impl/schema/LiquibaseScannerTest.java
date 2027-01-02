package com.docarchitect.core.scanner.impl.schema;

import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.ScannerTestBase;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests for {@link LiquibaseScanner}.
 */
class LiquibaseScannerTest extends ScannerTestBase {

    private final LiquibaseScanner scanner = new LiquibaseScanner();

    private static List<String> tables(ScanResult result) {
        return result.dataEntities().stream().map(table -> table.name() + " [" + table.primaryKey() + "] "
            + String.join(", ", table.fields().stream().map(DataEntity.Field::name).toList())).sorted().toList();
    }

    private static List<String> keys(ScanResult result) {
        return result.relationships().stream().map(Relationship::description).sorted().toList();
    }

    @Test
    void scan_withXml_returnsTheTablesAtTheEnd() throws IOException {
        createFile("resources/db/master.xml", """
            <?xml version="1.0" encoding="UTF-8"?>
            <databaseChangeLog xmlns="http://www.liquibase.org/xml/ns/dbchangelog">
                <property name="users" value="app_user"/>
                <include file="first.xml" relativeToChangelogFile="true"/>
                <include file="db/second.xml"/>
            </databaseChangeLog>
            """);
        createFile("resources/db/first.xml", """
            <databaseChangeLog>
                <changeSet id="1" author="sam">
                    <preConditions><sqlCheck expectedResult="0">CREATE TABLE no (id int)</sqlCheck></preConditions>
                    <createTable tableName="${users}">
                        <column name="id" type="BIGINT" autoIncrement="true"><constraints primaryKey="true"/></column>
                        <column name="old" type="VARCHAR(10)"/>
                        <column name="nick" type="VARCHAR(10)"/>
                    </createTable>
                    <createTable tableName="orders">
                        <column name="id" type="BIGINT"/>
                        <column name="user_id" type="BIGINT">
                            <constraints nullable="false" foreignKeyName="fk_user" references="app_user(id)"/>
                        </column>
                        <column name="parent_id" type="BIGINT"/>
                    </createTable>
                    <createTable tableName="gone"><column name="id" type="int"/></createTable>
                    <rollback><dropTable tableName="orders"/></rollback>
                </changeSet>
            </databaseChangeLog>
            """);
        createFile("resources/db/second.xml", """
            <databaseChangeLog>
                <changeSet id="2" author="sam">
                    <dropColumn tableName="app_user" columnName="old"/>
                    <renameColumn tableName="app_user" oldColumnName="nick" newColumnName="nickname"/>
                    <addColumn tableName="orders"><column name="payer_id" type="BIGINT"/></addColumn>
                    <addPrimaryKey tableName="orders" columnNames="id"/>
                    <addForeignKeyConstraint constraintName="fk_payer" baseTableName="orders" baseColumnNames="payer_id"
                                             referencedTableName="app_user" referencedColumnNames="id"/>
                    <addForeignKeyConstraint constraintName="fk_parent" baseTableName="orders" baseColumnNames="parent_id"
                                             referencedTableName="orders" referencedColumnNames="id"/>
                    <dropForeignKeyConstraint baseTableName="orders" constraintName="fk_user"/>
                    <dropTable tableName="gone"/>
                    <renameTable oldTableName="orders" newTableName="purchase"/>
                    <sql>CREATE TABLE note (id int PRIMARY KEY);</sql>
                </changeSet>
            </databaseChangeLog>
            """);

        ScanResult result = scanner.scan(context);

        assertThat(scanner.appliesTo(context)).isTrue();
        assertThat(tables(result)).containsExactly("app_user [id] id, nickname", "note [id] id",
            "purchase [id] id, user_id, parent_id, payer_id");
        assertThat(keys(result)).hasSize(2).noneMatch(key -> key.contains("user_id")).anyMatch(key -> key.contains("payer_id"));
    }

    @Test
    void scan_withYaml_readsListsOfColumnsAndDirectories() throws IOException {
        createFile("db/changelog.yaml", """
            databaseChangeLog:
              - includeAll:
                  path: changes
            """);
        createFile("db/changes/001.yaml", """
            databaseChangeLog:
              - changeSet:
                  id: 1
                  author: sam
                  changes:
                    - createTable:
                        tableName: team
                        columns:
                          - column: {name: id, type: int, constraints: {primaryKey: true}}
                          - column: {name: lead_id, type: int, constraints: {foreignKeyName: fk, referencedTableName: person, referencedColumnNames: id}}
                    - createTable:
                        tableName: person
                        columns:
                          - column: {name: id, type: int}
                    - sql: {sql: "ALTER TABLE person ADD COLUMN name text"}
                  rollback:
                    - dropTable: {tableName: team}
            """);

        ScanResult result = scanner.scan(context);

        assertThat(tables(result)).containsExactly("person [id] id, name", "team [id] id, lead_id");
        assertThat(keys(result)).hasSize(1).first().asString().contains("lead_id");
    }

    @Test
    void scan_withDocumentTypeOrOtherFiles_ignoresThem() throws IOException {
        createFile("bad.xml", """
            <!DOCTYPE databaseChangeLog [<!ENTITY secret SYSTEM "file:///etc/hostname">]>
            <databaseChangeLog><changeSet id="1" author="a"><sql>CREATE TABLE a (&secret; int)</sql></changeSet></databaseChangeLog>
            """);
        createFile("list.yaml", "- databaseChangeLog");
        createFile("pom.xml", "<project/>");

        ScanResult result = scanner.scan(context);

        assertThat(result.success()).isTrue();
        assertThat(result.dataEntities()).isEmpty();
    }
}
