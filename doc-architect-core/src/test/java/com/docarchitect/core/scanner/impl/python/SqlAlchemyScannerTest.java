package com.docarchitect.core.scanner.impl.python;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.ScannerTestBase;

/**
 * Functional tests for {@link SqlAlchemyScanner}.
 */
class SqlAlchemyScannerTest extends ScannerTestBase {

    private SqlAlchemyScanner scanner;

    @BeforeEach
    void setUpScanner() {
        scanner = new SqlAlchemyScanner();
    }

    @Test
    void scan_withLegacyColumnSyntax_extractsEntities() throws IOException {
        // Given: SQLAlchemy models using legacy Column syntax
        createFile("app/models.py", """
from sqlalchemy import Column, Integer, String
from sqlalchemy.ext.declarative import declarative_base

Base = declarative_base()

class User(Base):
    __tablename__ = 'users'

    id = Column(Integer, primary_key=True)
    username = Column(String(50), nullable=False)
    email = Column(String(100), unique=True)
""");

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should extract User entity with 3 fields
        assertThat(result.success()).isTrue();
        assertThat(result.dataEntities()).hasSize(1);

        DataEntity user = result.dataEntities().get(0);
        assertThat(user.name()).isEqualTo("users");
        assertThat(user.fields()).hasSize(3);
        assertThat(user.fields())
            .extracting(f -> f.name())
            .containsExactlyInAnyOrder("id", "username", "email");
    }

    @Test
    void scan_withMappedColumnSyntax_extractsEntities() throws IOException {
        // Given: SQLAlchemy 2.0+ models using mapped_column
        createFile("app/models.py", """
from sqlalchemy.orm import DeclarativeBase, Mapped, mapped_column

class Base(DeclarativeBase):
    pass

class Product(Base):
    __tablename__ = 'products'

    id: Mapped[int] = mapped_column(primary_key=True)
    name: Mapped[str] = mapped_column()
    price: Mapped[float] = mapped_column()
""");

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should extract Product entity with 3 fields
        assertThat(result.success()).isTrue();
        assertThat(result.dataEntities()).hasSize(1);

        DataEntity product = result.dataEntities().get(0);
        assertThat(product.name()).isEqualTo("products");
        assertThat(product.fields()).hasSize(3);
    }

    @Test
    void scan_withRelationships_createsRelationshipObjects() throws IOException {
        // Given: SQLAlchemy models with relationships
        createFile("app/models.py", """
from sqlalchemy import Column, Integer, String, ForeignKey
from sqlalchemy.orm import relationship, declarative_base

Base = declarative_base()

class Author(Base):
    __tablename__ = 'authors'
    id = Column(Integer, primary_key=True)
    books = relationship('Book', back_populates='author')

class Book(Base):
    __tablename__ = 'books'
    id = Column(Integer, primary_key=True)
    author_id = Column(Integer, ForeignKey('authors.id'))
    author = relationship('Author', back_populates='books')
""");

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should extract relationships
        assertThat(result.success()).isTrue();
        assertThat(result.dataEntities()).hasSize(2);
        assertThat(result.relationships()).isNotEmpty();
    }

    @Test
    void scan_withNoModels_returnsEmpty() throws IOException {
        // Given: Python file without SQLAlchemy models
        createFile("app/utils.py", """
def format_price(price):
    return f"${price:.2f}"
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
        // Given: Project with Python files
        createFile("app/test.py", "print('hello')");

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

    @Test
    void scan_withSqlModelTableTrue_extractsOnlyTables() throws IOException {
        // Given: SQLModel file with table=True entities and Pydantic schemas
        createFile("app/models.py", """
from sqlmodel import Field, Relationship, SQLModel

# Pydantic schema (NOT a database table)
class UserBase(SQLModel):
    email: str = Field(unique=True, index=True)
    is_active: bool = True

# Pydantic schema (NOT a database table)
class UserCreate(UserBase):
    password: str = Field(min_length=8)

# Database table (has table=True)
class User(UserBase, table=True):
    id: int = Field(primary_key=True)
    hashed_password: str = Field()

# Pydantic schema (NOT a database table)
class UserPublic(UserBase):
    id: int
""");

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should extract only User entity (not UserBase, UserCreate, or UserPublic)
        assertThat(result.success()).isTrue();
        assertThat(result.dataEntities()).hasSize(1);

        DataEntity user = result.dataEntities().get(0);
        assertThat(user.componentId()).isEqualTo("User");
        assertThat(user.name()).isEqualTo("user"); // table name inferred from class name
        // SQLModel also creates columns for the fields inherited from UserBase
        assertThat(user.fields()).extracting(DataEntity.Field::name)
            .containsExactly("email", "is_active", "id", "hashed_password");
    }

    @Test
    void scan_withSqlModelForeignKey_createsRelationships() throws IOException {
        // Given: SQLModel entities with foreign key
        createFile("app/models.py", """
import uuid
from sqlmodel import Field, Relationship, SQLModel

class User(SQLModel, table=True):
    id: uuid.UUID = Field(default_factory=uuid.uuid4, primary_key=True)
    email: str
    items: list["Item"] = Relationship(back_populates="owner")

class Item(SQLModel, table=True):
    id: uuid.UUID = Field(default_factory=uuid.uuid4, primary_key=True)
    title: str
    owner_id: uuid.UUID = Field(foreign_key="user.id", nullable=False)
    owner: "User" | None = Relationship(back_populates="items")
""");

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should extract 2 entities and relationships
        assertThat(result.success()).isTrue();
        assertThat(result.dataEntities()).hasSize(2);
        assertThat(result.relationships()).isNotEmpty();

        // Verify foreign key relationship was detected
        assertThat(result.relationships())
            .anyMatch(rel -> rel.sourceId().equals("Item") && rel.targetId().equals("User"));

        // The list of items is the other side of the same key
        assertThat(result.relationships())
            .noneMatch(rel -> rel.sourceId().equals("User") && rel.targetId().equals("Item"));
    }

    @Test
    void scan_withComplexSqlModelFile_detectsOnlyTablesNotSchemas() throws IOException {
        // Given: Complex SQLModel file with many schemas (like FastAPI example)
        createFile("app/models.py", """
from sqlmodel import Field, Relationship, SQLModel

class UserBase(SQLModel):
    email: str

class UserCreate(UserBase):
    password: str

class UserUpdate(UserBase):
    email: str | None = None
    password: str | None = None

class User(UserBase, table=True):
    id: int = Field(primary_key=True)
    hashed_password: str
    items: list["Item"] = Relationship(back_populates="owner")

class UserPublic(UserBase):
    id: int

class ItemBase(SQLModel):
    title: str
    description: str | None = None

class ItemCreate(ItemBase):
    pass

class ItemUpdate(ItemBase):
    title: str | None = None

class Item(ItemBase, table=True):
    id: int = Field(primary_key=True)
    owner_id: int = Field(foreign_key="user.id")
    owner: User | None = Relationship(back_populates="items")

class ItemPublic(ItemBase):
    id: int
    owner_id: int

class Message(SQLModel):
    message: str
""");

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should find exactly 2 entities (User and Item), not 11 schemas
        assertThat(result.success()).isTrue();
        assertThat(result.dataEntities())
            .hasSize(2)
            .extracting(DataEntity::componentId)
            .containsExactlyInAnyOrder("User", "Item");
    }

    @Test
    void scan_withTraditionalSqlAlchemy_stillWorks() throws IOException {
        // Given: Traditional SQLAlchemy models (should still work)
        createFile("app/models.py", """
from sqlalchemy import Column, Integer, String
from sqlalchemy.ext.declarative import declarative_base

Base = declarative_base()

class User(Base):
    __tablename__ = 'users'
    id = Column(Integer, primary_key=True)
    email = Column(String(100), nullable=False)
""");

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should still extract traditional SQLAlchemy models
        assertThat(result.success()).isTrue();
        assertThat(result.dataEntities()).hasSize(1);

        DataEntity user = result.dataEntities().get(0);
        assertThat(user.componentId()).isEqualTo("User");
        assertThat(user.name()).isEqualTo("users");
    }

    // ========== Pre-filtering Tests (Issue #101) ==========

    @Test
    void scan_withDjangoModels_skipsThemGracefully() throws IOException {
        // Given: Django models that would cause ArrayIndexOutOfBoundsException
        createFile("app/models.py", """
from django.db import models

class User(models.Model):
    username = models.CharField(max_length=100)
    email = models.EmailField()
    is_active = models.BooleanField(default=True)
""");

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should skip Django files without errors
        assertThat(result.success()).isTrue();
        assertThat(result.dataEntities()).isEmpty();
        // No ArrayIndexOutOfBoundsException should be thrown
    }

    @Test
    void scan_withMixedDjangoAndSqlAlchemy_extractsOnlySqlAlchemy() throws IOException {
        // Given: Project with both Django and SQLAlchemy models
        createFile("app/django_models.py", """
from django.db import models

class DjangoUser(models.Model):
    username = models.CharField(max_length=100)
""");

        createFile("app/sqlalchemy_models.py", """
from sqlalchemy import Column, Integer, String
from sqlalchemy.ext.declarative import declarative_base

Base = declarative_base()

class SqlAlchemyUser(Base):
    __tablename__ = 'users'
    id = Column(Integer, primary_key=True)
    username = Column(String(100))
""");

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should extract only SQLAlchemy entities
        assertThat(result.success()).isTrue();
        assertThat(result.dataEntities()).hasSize(1);
        assertThat(result.dataEntities().get(0).componentId()).isEqualTo("SqlAlchemyUser");
    }

    @Test
    void scan_withDjangoMigrations_skipsThemGracefully() throws IOException {
        // Given: Django migration files (common cause of parser errors)
        createFile("app/migrations/0001_initial.py", """
from django.db import migrations, models

class Migration(migrations.Migration):
    initial = True
    dependencies = []
    operations = [
        migrations.CreateModel(
            name='User',
            fields=[
                ('id', models.AutoField(primary_key=True)),
                ('username', models.CharField(max_length=100)),
            ],
        ),
    ]
""");

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should skip migration files without errors
        assertThat(result.success()).isTrue();
        assertThat(result.dataEntities()).isEmpty();
    }

    @Test
    void scan_withPlainPythonFiles_skipsThemGracefully() throws IOException {
        // Given: Plain Python files without ORM code
        createFile("app/utils.py", """
def calculate_total(items):
    return sum(item.price for item in items)

class Calculator:
    def add(self, a, b):
        return a + b
""");

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should skip plain Python files without errors
        assertThat(result.success()).isTrue();
        assertThat(result.dataEntities()).isEmpty();
    }

    @Test
    void scan_withSqlModelImports_processesCorrectly() throws IOException {
        // Given: SQLModel file (should be accepted by pre-filter)
        createFile("app/models.py", """
from sqlmodel import Field, SQLModel

class User(SQLModel, table=True):
    id: int = Field(primary_key=True)
    email: str
""");

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should process SQLModel files
        assertThat(result.success()).isTrue();
        assertThat(result.dataEntities()).hasSize(1);
    }

    @Test
    void scan_withComplexDjangoProject_skipsAllDjangoFiles() throws IOException {
        // Given: Complex Django project structure (like Saleor)
        createFile("schedulers/models.py", """
from django.db import models

class Schedule(models.Model):
    name = models.CharField(max_length=100)
    created_at = models.DateTimeField(auto_now_add=True)
""");

        createFile("shipping/models.py", """
from django.db import models

class ShippingMethod(models.Model):
    name = models.CharField(max_length=255)
    price = models.DecimalField(max_digits=10, decimal_places=2)
""");

        createFile("schedulers/migrations/0001_initial.py", """
from django.db import migrations, models

class Migration(migrations.Migration):
    initial = True
    dependencies = []
    operations = []
""");

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should skip all Django files gracefully (no ERROR logs)
        assertThat(result.success()).isTrue();
        assertThat(result.dataEntities()).isEmpty();
    }

    @Test
    void scan_withRealisticSqlModel_readsMultiLineAndUnquotedDefinitions() throws IOException {
        createFile("app/models.py", """
from sqlmodel import Field, Relationship, SQLModel

class User(SQLModel, table=True):
    id: int = Field(primary_key=True)
    nickname: str | None = None
    items: list[Item] = Relationship(back_populates="owner")

class Item(SQLModel, table=True):
    id: int | None = Field(default=None, primary_key=True)
    owner_id: int = Field(
        foreign_key="user.id", nullable=False, ondelete="CASCADE"
    )
""");

        ScanResult result = scanner.scan(context);

        assertThat(result.dataEntities()).flatExtracting(DataEntity::fields).containsExactlyInAnyOrder(
            new DataEntity.Field("id", "Integer", false, null),
            new DataEntity.Field("nickname", "String", true, null),
            new DataEntity.Field("id", "Integer", false, null),
            new DataEntity.Field("owner_id", "Integer", false, null));
        assertThat(result.relationships()).extracting(rel -> rel.sourceId() + ">" + rel.targetId())
            .containsExactly("Item>User");
    }

    @Test
    void scan_withClassicForeignKeyAndMixin_linksTablesByClassName() throws IOException {
        createFile("app/mixins.py", """
from sqlalchemy import Column, DateTime

class Timestamps:
    created_at = Column(DateTime, nullable=False)
""");
        createFile("app/models.py", """
from sqlalchemy import Column, ForeignKey, Integer

class Customer(Base):
    __tablename__ = "customers"
    id = Column(Integer, primary_key=True)

class Order(Timestamps, Base):
    __tablename__ = "orders"
    id = Column(Integer, primary_key=True)
    customer_id = Column(Integer, ForeignKey("customers.id"), nullable=False)
""");

        ScanResult result = scanner.scan(context);

        assertThat(result.relationships()).extracting(rel -> rel.sourceId() + ">" + rel.targetId())
            .containsExactly("Order>Customer");
        assertThat(result.dataEntities()).filteredOn(entity -> entity.name().equals("orders")).singleElement()
            .satisfies(orders -> assertThat(orders.fields()).extracting(DataEntity.Field::name)
                .containsExactly("created_at", "id", "customer_id"));
    }

    @Test
    void scan_withTablesWithoutClasses_findsColumnsAndKeys() throws IOException {
        createFile("models.py", """
            from sqlalchemy import Column, ForeignKey, Integer, String, Table
            from sqlalchemy.orm import declarative_base, relationship
            Model = declarative_base()

            order_tags = Table(
                "order_tags",
                Model.metadata,
                Column("order_id", Integer, ForeignKey("orders.id"), primary_key=True),
                Column("tag_id", ForeignKey("tags.id")),
            )

            class Order(Model):
                __tablename__ = "orders"
                id = Column(Integer, primary_key=True)
                tags = relationship("Tag", secondary=order_tags)

            class Tag(Model):
                __tablename__ = "tags"
                id = Column(Integer, primary_key=True)
            """);

        ScanResult result = scanner.scan(context);

        assertThat(result.dataEntities()).extracting(DataEntity::name).containsExactlyInAnyOrder("order_tags", "orders", "tags");
        assertThat(result.relationships()).extracting(r -> r.sourceId() + " -> " + r.targetId())
            .containsExactlyInAnyOrder("order_tags -> Order", "order_tags -> Tag");
    }

    @Test
    void scan_withMixinsAndRequestClasses_findsOnlyTheRealTablesAndKeys() throws IOException {
        createFile("shop/base.py", """
            from sqlalchemy.orm import DeclarativeBase
            class Base(DeclarativeBase):
                pass

            class Owned(Base):
                __abstract__ = True
                created = Column(DateTime)

            class TeamMixin:
                @declared_attr
                def team_id(cls):
                    return Column(Integer, ForeignKey("teams.id"))
            """);
        createFile("shop/api.py", """
            from sqlalchemy.orm import Session
            class OrderBase(BaseModel):
                name: str
            class Order(OrderBase):
                id: int
            """);
        createFile("shop/models.py", """
            from sqlalchemy import Column, ForeignKey, Integer
            class Order(Owned, TeamMixin):
                __tablename__ = "orders"
                id = Column(Integer, primary_key=True)
                user_id = Column(Integer, ForeignKey(User.id))

            class User(Base):
                __tablename__ = "users"
                id = Column(Integer, primary_key=True)
                orders = relationship("Order")

            class Team(Base):
                __tablename__ = "teams"
                id = Column(Integer, primary_key=True)
            """);
        createFile("migrations/versions/1.py", """
            from sqlalchemy import Column
            down_revision = None
            class OldOrder(Base):
                __tablename__ = "old_orders"
                id = Column(Integer, primary_key=True)
            """);

        ScanResult result = scanner.scan(context);

        assertThat(result.dataEntities()).extracting(DataEntity::name).containsExactlyInAnyOrder("orders", "users", "teams");
        assertThat(result.relationships()).extracting(r -> r.sourceId() + " -> " + r.targetId())
            .containsExactlyInAnyOrder("Order -> User", "Order -> Team");
    }
}
