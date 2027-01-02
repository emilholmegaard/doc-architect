package com.docarchitect.core.scanner.impl.python;

import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.ScannerTestBase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Functional tests for {@link DjangoOrmScanner}.
 */
class DjangoOrmScannerTest extends ScannerTestBase {

    private DjangoOrmScanner scanner;

    @BeforeEach
    void setUpScanner() {
        scanner = new DjangoOrmScanner();
    }

    @Test
    void scan_withSimpleModel_extractsEntity() throws IOException {
        // Given: Django model with basic fields
        createFile("app/models.py", """
            from django.db import models

            class User(models.Model):
                username = models.CharField(max_length=50)
                email = models.EmailField()
                created_at = models.DateTimeField(auto_now_add=True)
            """);

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should extract User entity with 3 fields
        assertThat(result.success()).isTrue();
        assertThat(result.dataEntities()).hasSize(1);

        DataEntity user = result.dataEntities().get(0);
        assertThat(user.componentId()).isEqualTo("User");
        assertThat(user.name()).isEqualTo("user"); // table name (snake_case)
        // Django scanner should find at least the explicitly defined fields
        assertThat(user.fields()).hasSizeGreaterThanOrEqualTo(3);
        assertThat(user.fields())
            .extracting(f -> f.name())
            .contains("id", "username", "email");
    }

    @Test
    void scan_withRelationships_detectsRelationships() throws IOException {
        // Given: Django models with ForeignKey and ManyToMany
        createFile("app/models.py", """
            from django.db import models

            class Author(models.Model):
                name = models.CharField(max_length=100)

            class Book(models.Model):
                title = models.CharField(max_length=200)
                author = models.ForeignKey(Author, on_delete=models.CASCADE)

            class Category(models.Model):
                books = models.ManyToManyField(Book)
            """);

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should extract all entities
        assertThat(result.success()).isTrue();
        assertThat(result.dataEntities()).hasSize(3);
        assertThat(result.relationships()).extracting(Relationship::description)
            .containsExactlyInAnyOrder("Foreign key: Book.author_id -> Author", "Many to many: Category.books -> Book");
    }

    @Test
    void scan_withNoModels_returnsEmpty() throws IOException {
        // Given: Python file without Django models
        createFile("app/views.py", """
            from django.http import JsonResponse

            def index(request):
                return JsonResponse({'status': 'ok'})
            """);

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should return empty result
        assertThat(result.success()).isTrue();
        assertThat(result.dataEntities()).isEmpty();
    }

    @Test
    void scan_withNoPythonFiles_returnsEmptyResult() throws IOException {
        // Given: No Python files in project
        createDirectory("src/main/java");

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should return empty result
        assertThat(result.success()).isTrue();
        assertThat(result.dataEntities()).isEmpty();
    }

    @Test
    void appliesTo_withPythonFiles_returnsTrue() throws IOException {
        // Given: Project with Django models file
        createFile("app/models.py", "from django.db import models");

        // When: appliesTo is checked
        boolean applies = scanner.appliesTo(context);

        // Then: Should return true
        assertThat(applies).isTrue();
    }

    @Test
    void appliesTo_withoutPythonFiles_returnsFalse() throws IOException {
        // Given: Project without Python files
        createDirectory("src/main/java");

        // When: appliesTo is checked
        boolean applies = scanner.appliesTo(context);

        // Then: Should return false
        assertThat(applies).isFalse();
    }

    // ========== Pre-filtering Tests (Issue #101) ==========

    @Test
    void scan_withSqlAlchemyModels_skipsThemGracefully() throws IOException {
        // Given: SQLAlchemy models that would cause ArrayIndexOutOfBoundsException
        createFile("app/models.py", """
            from sqlalchemy import Column, Integer, String
            from sqlalchemy.ext.declarative import declarative_base

            Base = declarative_base()

            class User(Base):
                __tablename__ = 'users'
                id = Column(Integer, primary_key=True)
                username = Column(String(100))
            """);

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should skip SQLAlchemy files without errors
        assertThat(result.success()).isTrue();
        assertThat(result.dataEntities()).isEmpty();
        // No ArrayIndexOutOfBoundsException should be thrown
    }

    @Test
    void scan_withMixedSqlAlchemyAndDjango_extractsOnlyDjango() throws IOException {
        // Given: Project with both SQLAlchemy and Django models
        createFile("app/sqlalchemy_models.py", """
            from sqlalchemy import Column, Integer, String
            from sqlalchemy.ext.declarative import declarative_base

            Base = declarative_base()

            class SqlAlchemyUser(Base):
                __tablename__ = 'users'
                id = Column(Integer, primary_key=True)
            """);

        createFile("app/django_models.py", """
            from django.db import models

            class DjangoUser(models.Model):
                username = models.CharField(max_length=100)
            """);

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should extract only Django entities
        assertThat(result.success()).isTrue();
        assertThat(result.dataEntities()).hasSize(1);
        assertThat(result.dataEntities().get(0).componentId()).isEqualTo("DjangoUser");
    }

    @Test
    void scan_withSqlModelFiles_skipsThemGracefully() throws IOException {
        // Given: SQLModel file (should be skipped by Django scanner)
        createFile("app/models.py", """
            from sqlmodel import Field, SQLModel

            class User(SQLModel, table=True):
                id: int = Field(primary_key=True)
                email: str
            """);

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should skip SQLModel files without errors
        assertThat(result.success()).isTrue();
        assertThat(result.dataEntities()).isEmpty();
    }

    @Test
    void scan_withPlainPythonFiles_skipsThemGracefully() throws IOException {
        // Given: Plain Python files without ORM code
        createFile("app/models.py", """
            class DataProcessor:
                def process(self, data):
                    return data.upper()

            def helper_function():
                pass
            """);

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should skip plain Python files without errors
        assertThat(result.success()).isTrue();
        assertThat(result.dataEntities()).isEmpty();
    }

    @Test
    void scan_withRealDjangoProject_processesCorrectly() throws IOException {
        // Given: Real Django project structure
        createFile("products/models.py", """
            from django.db import models

            class Product(models.Model):
                name = models.CharField(max_length=255)
                price = models.DecimalField(max_digits=10, decimal_places=2)
                created_at = models.DateTimeField(auto_now_add=True)
            """);

        createFile("users/models.py", """
            from django.db import models

            class User(models.Model):
                username = models.CharField(max_length=100, unique=True)
                email = models.EmailField()
            """);

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should process Django models correctly
        assertThat(result.success()).isTrue();
        assertThat(result.dataEntities()).hasSize(2);
        assertThat(result.dataEntities())
            .extracting(DataEntity::componentId)
            .containsExactlyInAnyOrder("Product", "User");
    }

    @Test
    void scan_withBaseClassesInOtherFiles_keepsTheFieldsOfEachModelApart() throws IOException {
        createFile("core/models.py", """
            from django.db import models

            class Dated(models.Model):
                created_at = models.DateTimeField(auto_now_add=True)  # when (roughly)

                class Meta:
                    abstract = True
            """);
        createFile("account/models.py", """
            from django.contrib.auth.models import AbstractBaseUser

            class User(AbstractBaseUser, Dated):
                \"""Someone who
                buys = models.CharField()
                \"""
                email = models.EmailField(unique=True)
            """);
        createFile("editor/models.py", """
            from pydantic import BaseModel as UnsafeBaseModel

            class StrictModel(UnsafeBaseModel):
                size: int = Field(default=1)

            class Block(StrictModel):
                name: str = Field(alias="n")
            """);
        createFile("order/models/order.py", """
            from django.db import models
            from ..core.models import Dated

            class Status(models.TextChoices):
                NEW = "new"

            class Order(Dated):
                user = models.ForeignKey(
                    settings.AUTH_USER_MODEL,
                    null=True,
                    on_delete=models.SET_NULL,
                )
                parent = models.ForeignKey("self", on_delete=models.CASCADE)
                shop = models.OneToOneField(to="shop.Shop", primary_key=True, on_delete=models.CASCADE)
                total: "models.BigIntegerField[int, int]" = models.BigIntegerField()

                class Meta:
                    db_table = "orders"

                def save(self):
                    local = models.CharField()

            class GiftOrder(Order):
                note = models.TextField()

            class OldOrder(Order):
                class Meta:
                    proxy = True
            """);

        ScanResult result = scanner.scan(context);

        assertThat(result.dataEntities()).extracting(table -> table.name() + " [" + table.primaryKey() + "] "
            + table.fields().stream().map(f -> f.name() + ":" + f.dataType() + (f.nullable() ? "?" : "")).toList())
            .containsExactlyInAnyOrder(
                "user [id] [id:AutoField, email:VARCHAR, created_at:DATETIME]",
                "orders [shop_id] [user_id:ForeignKey?, parent_id:ForeignKey, shop_id:OneToOneField, total:BIGINT, created_at:DATETIME]",
                "gift_order [orders_ptr_id] [orders_ptr_id:AutoField, note:VARCHAR]");
        assertThat(result.relationships()).extracting(r -> r.sourceId() + " -> " + r.targetId())
            .containsExactlyInAnyOrder("Order -> User", "Order -> Order", "Order -> Shop", "GiftOrder -> Order");
    }

    @Test
    void scan_withKeysInABaseClass_givesThemToEachModel() throws IOException {
        createFile("shop/base.py", """
            from django.db import models
            class AuditModel(models.Model):
                created_by = models.ForeignKey("shop.User", on_delete=models.SET_NULL, null=True)
                class Meta:
                    abstract = True
            """);
        createFile("shop/models.py", """
            from django.db import models
            from .base import AuditModel
            class User(models.Model):
                name = models.CharField(max_length=10)
            class Order(AuditModel):
                items = models.ManyToManyField("Item", through="OrderItem")
            class Item(AuditModel):
                pass
            class OrderItem(models.Model):
                order = models.ForeignKey(Order, on_delete=models.CASCADE)
                item = models.ForeignKey(Item, on_delete=models.CASCADE)
            """);

        ScanResult result = scanner.scan(context);

        assertThat(result.dataEntities()).hasSize(4);
        assertThat(result.relationships()).hasSize(4)
            .filteredOn(relationship -> relationship.targetId().endsWith("User")).hasSize(2);
    }
}
