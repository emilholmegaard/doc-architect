package com.docarchitect.core.scanner;

import com.docarchitect.core.scanner.impl.java.KotlinJpaScanner;
import com.docarchitect.core.scanner.impl.php.DoctrineEntityScanner;
import com.docarchitect.core.scanner.impl.php.EloquentModelScanner;
import com.docarchitect.core.scanner.impl.python.DjangoOrmScanner;
import com.docarchitect.core.scanner.impl.python.SqlAlchemyScanner;
import com.docarchitect.core.scanner.impl.schema.AvroSchemaScanner;
import com.docarchitect.core.scanner.impl.schema.GraphQLScanner;
import com.docarchitect.core.scanner.impl.schema.ProtobufSchemaScanner;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/** Every entity has to lead to the file that defines it. */
class EntitySourceTest extends ScannerTestBase {

    static Stream<Arguments> scanners() {
        return Stream.of(
            arguments(new DjangoOrmScanner(), "shop/models.py", """
                from django.db import models
                class %s(models.Model):
                    name = models.CharField(max_length=10)
                """),
            arguments(new SqlAlchemyScanner(), "shop/tables.py", """
                from sqlalchemy import Column, Integer
                from sqlalchemy.orm import declarative_base
                Base = declarative_base()
                class %s(Base):
                    __tablename__ = "%1$s"
                    id = Column(Integer, primary_key=True)
                """),
            arguments(new KotlinJpaScanner(), "shop/Item.kt", """
                package shop
                import jakarta.persistence.*
                @Entity
                class %s(@Id val id: Long)
                """),
            arguments(new DoctrineEntityScanner(), "src/Entity/Item.php", """
                <?php
                namespace App\\Entity;
                use Doctrine\\ORM\\Mapping as ORM;
                #[ORM\\Entity]
                class %s { #[ORM\\Id] #[ORM\\Column] private int $id; }
                """),
            arguments(new EloquentModelScanner(), "app/Models/Item.php", """
                <?php
                namespace App\\Models;
                use Illuminate\\Database\\Eloquent\\Model;
                class %s extends Model { protected $fillable = ['name']; }
                """),
            arguments(new ProtobufSchemaScanner(), "proto/item.proto", """
                syntax = "proto3";
                message %s { string name = 1; }
                """),
            arguments(new AvroSchemaScanner(), "avro/item.avsc", """
                {"type": "record", "name": "%s", "fields": [{"name": "id", "type": "long"}]}
                """),
            arguments(new GraphQLScanner(), "api/item.graphql", """
                type %s { id: ID! }
                input %1$sInput { id: ID! }
                """));
    }

    @ParameterizedTest
    @MethodSource("scanners")
    void scan_withTwoFiles_namesTheFileOfEachEntity(Scanner scanner, String file, String content) throws IOException {
        createFile("one/" + file, content.formatted("Item"));
        createFile("two/" + file, content.formatted("Price"));

        assertThat(scanner.scan(context).dataEntities()).hasSizeGreaterThanOrEqualTo(2).allSatisfy(entity ->
            assertThat(entity.source()).isEqualTo((entity.name().toLowerCase().contains("item") ? "one/" : "two/") + file));
    }
}
