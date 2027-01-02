package com.docarchitect.core.scanner.impl.dotnet;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.ScannerTestBase;

/**
 * Functional tests for {@link EntityFrameworkScanner}.
 */
class EntityFrameworkScannerTest extends ScannerTestBase {

    private EntityFrameworkScanner scanner;

    @BeforeEach
    void setUpScanner() {
        scanner = new EntityFrameworkScanner();
    }

    @Disabled
    void scan_withDbContext_extractsEntities() throws IOException {
        // Given: DbContext with DbSet properties
        createFile("Data/AppDbContext.cs", """
using Microsoft.EntityFrameworkCore;

public class AppDbContext : DbContext
{
    public DbSet<User> Users { get; set; }
    public DbSet<Post> Posts { get; set; }
}

public class User
{
    public int Id { get; set; }
    public string Username { get; set; }
}

public class Post
{
    public int Id { get; set; }
    public string Title { get; set; }
}
""");

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should extract entities
        assertThat(result.success()).isTrue();
        assertThat(result.dataEntities()).hasSizeGreaterThanOrEqualTo(2);

        assertThat(result.dataEntities())
            .extracting(DataEntity::name)
            .contains("User", "Post");
    }

    @Disabled
    void scan_withNavigationProperties_detectsRelationships() throws IOException {
        // Given: Entities with navigation properties
        createFile("Models/Order.cs", """
using System.Collections.Generic;

public class Order
{
    public int Id { get; set; }
    public int CustomerId { get; set; }
    public Customer Customer { get; set; }
}

public class Customer
{
    public int Id { get; set; }
    public List<Order> Orders { get; set; }
}
""");

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should detect relationships
        assertThat(result.success()).isTrue();
        assertThat(result.relationships()).isNotEmpty();
    }

    @Test
    void scan_withNoCSharpFiles_returnsEmpty() throws IOException {
        // Given: No C# files in project
        createDirectory("src/main/java");

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should return empty result
        assertThat(result.success()).isTrue();
        assertThat(result.dataEntities()).isEmpty();
    }

    @Test
    void appliesTo_withCSharpFiles_returnsTrue() throws IOException {
        // Given: Project with C# files and Entity Framework dependency
        createFile("Data/Test.cs", "public class Test { }");

        // Create mock dependency scan result with Entity Framework
        ScanResult depResult = new ScanResult(
            "nuget-dependencies",
            true,
            List.of(),  // components
            List.of(new com.docarchitect.core.model.Dependency("test-component", "Microsoft.EntityFrameworkCore", "Microsoft.EntityFrameworkCore", "8.0.0", "compile", true)),  // dependencies
            List.of(),  // apiEndpoints
            List.of(),  // messageFlows
            List.of(),  // dataEntities
            List.of(),  // relationships
            List.of(),  // warnings
            List.of(),  // errors
            com.docarchitect.core.scanner.ScanStatistics.empty()  // statistics
        );

        Map<String, ScanResult> previousResults = Map.of("nuget-dependencies", depResult);
        ScanContext contextWithDeps = new ScanContext(tempDir, List.of(tempDir), Map.of(), Map.of(), previousResults);

        // When: appliesTo is checked
        boolean applies = scanner.appliesTo(contextWithDeps);

        // Then: Should return true
        assertThat(applies).isTrue();
    }

    @Test
    void appliesTo_withoutCSharpFiles_returnsFalse() throws IOException {
        // Given: Project without C# files
        createDirectory("src/main/java");

        // When: appliesTo is checked
        boolean applies = scanner.appliesTo(context);

        // Then: Should return false
        assertThat(applies).isFalse();
    }

    @Test
    void scan_efCoreEntity_identifiesPrimaryKeyByIdConvention() throws IOException {
        // Given: Entity with Id field (EF convention)
        createFile("Data/AppDbContext.cs", """
using Microsoft.EntityFrameworkCore;

public class AppDbContext : DbContext
{
    public DbSet<Product> Products { get; set; }
}
""");

        createFile("Models/Product.cs", """
public class Product
{
    public int Id { get; set; }
    public string Name { get; set; }
    public decimal Price { get; set; }
}
""");

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should identify Id as primary key
        assertThat(result.success()).isTrue();
        assertThat(result.dataEntities()).hasSize(1);

        DataEntity entity = result.dataEntities().get(0);
        assertThat(entity.name()).isEqualTo("Products");
        assertThat(entity.primaryKey()).isEqualTo("Id");
        assertThat(entity.fields())
            .extracting(DataEntity.Field::name)
            .containsExactlyInAnyOrder("Id", "Name", "Price");
    }

    @Test
    void scan_efCoreEntity_identifiesPrimaryKeyByClassNameIdConvention() throws IOException {
        // Given: Entity with ProductId field (EF convention)
        createFile("Data/AppDbContext.cs", """
using Microsoft.EntityFrameworkCore;

public class AppDbContext : DbContext
{
    public DbSet<Product> Products { get; set; }
}
""");

        createFile("Models/Product.cs", """
public class Product
{
    public int ProductId { get; set; }
    public string Name { get; set; }
}
""");

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should identify ProductId as primary key
        assertThat(result.success()).isTrue();
        assertThat(result.dataEntities()).hasSize(1);

        DataEntity entity = result.dataEntities().get(0);
        assertThat(entity.name()).isEqualTo("Products");
        assertThat(entity.primaryKey()).isEqualTo("ProductId");
    }

    @Test
    void scan_efCoreEntity_identifiesPrimaryKeyByKeyAttribute() throws IOException {
        // Given: Entity with [Key] attribute
        createFile("Data/AppDbContext.cs", """
using Microsoft.EntityFrameworkCore;

public class AppDbContext : DbContext
{
    public DbSet<User> Users { get; set; }
}
""");

        createFile("Models/User.cs", """
using System.ComponentModel.DataAnnotations;

public class User
{
    [Key]
    public string Username { get; set; }
    public string Email { get; set; }
}
""");

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should identify Username as primary key
        assertThat(result.success()).isTrue();
        assertThat(result.dataEntities()).hasSize(1);

        DataEntity entity = result.dataEntities().get(0);
        assertThat(entity.name()).isEqualTo("Users");
        assertThat(entity.primaryKey()).isEqualTo("Username");
    }

    @Test
    void scan_efCoreEntity_onlyPrimaryKeyFieldIdentified() throws IOException {
        // Given: Entity with multiple non-nullable fields but only one PK
        createFile("Data/CatalogDbContext.cs", """
using Microsoft.EntityFrameworkCore;

public class CatalogDbContext : DbContext
{
    public DbSet<CatalogItem> CatalogItems { get; set; }
}
""");

        createFile("Models/CatalogItem.cs", """
public class CatalogItem
{
    public int Id { get; set; }
    public string Name { get; set; }
    public string Description { get; set; }
    public decimal Price { get; set; }
}
""");

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Only Id should be identified as primary key
        assertThat(result.success()).isTrue();
        assertThat(result.dataEntities()).hasSize(1);

        DataEntity entity = result.dataEntities().get(0);
        assertThat(entity.name()).isEqualTo("CatalogItems");
        assertThat(entity.primaryKey()).isEqualTo("Id");

        // Verify all fields are present
        assertThat(entity.fields())
            .extracting(DataEntity.Field::name)
            .containsExactlyInAnyOrder("Id", "Name", "Description", "Price");
    }

    @Test
    void scan_efCoreEntity_noPrimaryKey_returnsNull() throws IOException {
        // Given: Entity without conventional primary key
        createFile("Data/AppDbContext.cs", """
using Microsoft.EntityFrameworkCore;

public class AppDbContext : DbContext
{
    public DbSet<Settings> Settings { get; set; }
}
""");

        createFile("Models/Settings.cs", """
public class Settings
{
    public string ConfigKey { get; set; }
    public string ConfigValue { get; set; }
}
""");

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Primary key should be null
        assertThat(result.success()).isTrue();
        assertThat(result.dataEntities()).hasSize(1);

        DataEntity entity = result.dataEntities().get(0);
        assertThat(entity.primaryKey()).isNull();
    }

    @Test
    void scan_fluentApiConfiguration_detectsEntity() throws IOException {
        // Given: Entity configured via Fluent API in OnModelCreating
        createFile("Data/AppDbContext.cs", """
using Microsoft.EntityFrameworkCore;

public class AppDbContext : DbContext
{
    protected override void OnModelCreating(ModelBuilder modelBuilder)
    {
        modelBuilder.Entity<Product>(entity =>
        {
            entity.ToTable("Products");
            entity.HasKey(e => e.Id);
        });

        modelBuilder.Entity<Category>();
    }
}
""");

        createFile("Models/Product.cs", """
public class Product
{
    public int Id { get; set; }
    public string Name { get; set; }
    public decimal Price { get; set; }
}
""");

        createFile("Models/Category.cs", """
public class Category
{
    public int Id { get; set; }
    public string Name { get; set; }
}
""");

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should detect entities from Fluent API
        assertThat(result.success()).isTrue();
        assertThat(result.dataEntities()).hasSizeGreaterThanOrEqualTo(2);
        assertThat(result.dataEntities())
            .extracting(DataEntity::name)
            .contains("Products", "Categories");
    }

    @Test
    void scan_baseEntityInheritance_detectsAllEntities() throws IOException {
        // Given: Entities inheriting from BaseEntity
        createFile("Models/BaseEntity.cs", """
public class BaseEntity
{
    public int Id { get; set; }
    public DateTime CreatedAt { get; set; }
    public DateTime UpdatedAt { get; set; }
}
""");

        createFile("Models/Product.cs", """
public class Product : BaseEntity
{
    public string Name { get; set; }
    public decimal Price { get; set; }
}
""");

        createFile("Models/Order.cs", """
public class Order : BaseEntity
{
    public string OrderNumber { get; set; }
    public decimal Total { get; set; }
}
""");

        createFile("Data/AppDbContext.cs", """
using Microsoft.EntityFrameworkCore;

public class AppDbContext : DbContext
{
    public DbSet<Product> Products { get; set; }
    public DbSet<Order> Orders { get; set; }
}
""");

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should detect Product and Order (and possibly BaseEntity if discovered)
        assertThat(result.success()).isTrue();
        assertThat(result.dataEntities()).hasSizeGreaterThanOrEqualTo(2);
        assertThat(result.dataEntities())
            .extracting(DataEntity::name)
            .contains("Products", "Orders");
    }

    @Test
    void scan_auditableEntityPattern_detectsEntities() throws IOException {
        // Given: Entities inheriting from AuditableEntity (common pattern)
        createFile("Models/AuditableEntity.cs", """
public class AuditableEntity
{
    public int Id { get; set; }
    public string CreatedBy { get; set; }
    public DateTime CreatedDate { get; set; }
    public string ModifiedBy { get; set; }
    public DateTime? ModifiedDate { get; set; }
}
""");

        createFile("Models/Invoice.cs", """
public class Invoice : AuditableEntity
{
    public string InvoiceNumber { get; set; }
    public decimal Amount { get; set; }
}
""");

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should detect Invoice through inheritance pattern
        assertThat(result.success()).isTrue();
        assertThat(result.dataEntities())
            .extracting(DataEntity::name)
            .contains("Invoices");
    }

    @Test
    void scan_multipleDbContexts_detectsAllEntities() throws IOException {
        // Given: Multiple DbContext classes
        createFile("Data/CatalogDbContext.cs", """
using Microsoft.EntityFrameworkCore;

public class CatalogDbContext : DbContext
{
    public DbSet<Product> Products { get; set; }
    public DbSet<Category> Categories { get; set; }
}
""");

        createFile("Data/OrderingDbContext.cs", """
using Microsoft.EntityFrameworkCore;

public class OrderingDbContext : DbContext
{
    public DbSet<Order> Orders { get; set; }
    public DbSet<OrderItem> OrderItems { get; set; }
}
""");

        createFile("Models/Product.cs", """
public class Product
{
    public int Id { get; set; }
    public string Name { get; set; }
}
""");

        createFile("Models/Category.cs", """
public class Category
{
    public int Id { get; set; }
    public string Name { get; set; }
}
""");

        createFile("Models/Order.cs", """
public class Order
{
    public int Id { get; set; }
    public string OrderNumber { get; set; }
}
""");

        createFile("Models/OrderItem.cs", """
public class OrderItem
{
    public int Id { get; set; }
    public int Quantity { get; set; }
}
""");

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should detect all entities from both contexts
        assertThat(result.success()).isTrue();
        assertThat(result.dataEntities()).hasSizeGreaterThanOrEqualTo(4);
        assertThat(result.dataEntities())
            .extracting(DataEntity::name)
            .contains("Products", "Categories", "Orders", "OrderItems");
    }

    @Test
    void scan_complexNavigationProperties_extractsRelationships() throws IOException {
        // Given: Complex entity relationships
        createFile("Data/AppDbContext.cs", """
using Microsoft.EntityFrameworkCore;

public class AppDbContext : DbContext
{
    public DbSet<Blog> Blogs { get; set; }
    public DbSet<Post> Posts { get; set; }
    public DbSet<Comment> Comments { get; set; }
}
""");

        createFile("Models/Blog.cs", """
using System.Collections.Generic;

public class Blog
{
    public int Id { get; set; }
    public string Name { get; set; }
    public ICollection<Post> Posts { get; set; }
}
""");

        createFile("Models/Post.cs", """
using System.Collections.Generic;

public class Post
{
    public int Id { get; set; }
    public string Title { get; set; }
    public int BlogId { get; set; }
    public Blog Blog { get; set; }
    public List<Comment> Comments { get; set; }
}
""");

        createFile("Models/Comment.cs", """
public class Comment
{
    public int Id { get; set; }
    public string Text { get; set; }
    public int PostId { get; set; }
    public Post Post { get; set; }
}
""");

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should detect relationships
        assertThat(result.success()).isTrue();
        assertThat(result.relationships()).isNotEmpty();

        // Verify entities were detected
        assertThat(result.dataEntities())
            .extracting(DataEntity::name)
            .contains("Blogs", "Posts", "Comments");
    }

    @Test
    void scan_withBaseClassAndNullableNavigation_findsKeyAndRelationships() throws IOException {
        createFile("Entities/BaseEntity.cs", """
            public abstract class BaseEntity
            {
                public virtual int Id { get; protected set; }
            }
            """);
        createFile("Entities/Brand.cs", """
            public class Brand : BaseEntity
            {
                public string Name { get; private set; }
                public IReadOnlyCollection<Product> Products { get; private set; }
            }
            """);
        createFile("Entities/Product.cs", """
            public class Product : BaseEntity
            {
                public int BrandId { get; private set; }
                public Brand? Brand { get; private set; }
            }
            """);

        ScanResult result = scanner.scan(context);

        assertThat(result.dataEntities()).hasSize(2)
            .allSatisfy(entity -> assertThat(entity.primaryKey()).isEqualTo("Id"));
        assertThat(result.relationships()).extracting(rel -> rel.sourceId() + ">" + rel.targetId())
            .containsExactly("Product>Brand");
    }

    @Test
    void scan_withFluentMigratorKeys_findsRelationships() throws IOException {
        createFile("Domain/Order.cs", """
            public partial class Customer : BaseEntity { public string Name { get; set; } }
            public partial class Order : BaseEntity { public int CustomerId { get; set; } public int StoreId { get; set; } }
            public class CreateOrderRequest : BaseEntity { public int CustomerId { get; set; } }
            """);
        createFile("Data/OrderBuilder.cs", """
            table.WithColumn(nameof(Order.StoreId)).AsInt32()
                .WithColumn(GetColumnName(typeof(Order), nameof(Order.CustomerId))).AsInt32().Nullable().ForeignKey<Customer>(onDelete: Rule.None);
            """);

        ScanResult result = scanner.scan(context);

        assertThat(result.dataEntities()).extracting(e -> e.componentId()).containsExactlyInAnyOrder("Customer", "Order");
        assertThat(result.relationships()).extracting(r -> r.description()).containsExactly("Foreign key: Order.CustomerId -> Customer");
    }

    @Test
    void scan_withModernContext_findsTablesNamesAndKeys() throws IOException {
        createFile("Api/Order.cs", "public class Order { public string Text { get; set; } }");
        createFile("Data/ShopContext.cs", """
            public sealed class ShopDbContext(DbContextOptions<ShopDbContext> options) : IdentityDbContext<User>(options)
            {
                public DbSet<Order> Orders => Set<Order>();
                public virtual DbSet<User> People { get; init; }
                /* public DbSet<Old> Olds => Set<Old>(); */
            }
            """);
        createFile("Data/Order.cs", """
            public class Order
            {
                public int Id { get; set; }
                public ICollection<Line> Lines { get; private set; }
                public virtual Address? Shipping { get; set; }
            }
            """);
        createFile("Data/Line.cs", "public class Line {\n public int Id { get; set; }\n public int OrderId { get; set; }\n}");
        createFile("Data/Address.cs", "public class Address {\n public int Id { get; set; }\n public int? OrderId { get; set; }\n}");
        createFile("Data/User.cs", "public class User {\n public int Id { get; set; }\n}");
        createFile("Data/AddressConfiguration.cs", """
            public class AddressConfiguration : IEntityTypeConfiguration<Address>
            {
                public void Configure(EntityTypeBuilder<Address> builder) { builder.ToTable("order_addresses"); }
            }
            """);

        ScanResult result = scanner.scan(context);

        assertThat(result.dataEntities()).filteredOn(e -> !e.fields().stream().allMatch(f -> f.name().equals("Text")))
            .extracting(DataEntity::name).containsExactlyInAnyOrder("Orders", "People", "Line", "order_addresses");
        assertThat(result.relationships()).extracting(r -> r.sourceId() + " -> " + r.targetId())
            .containsExactlyInAnyOrder("Line -> Order", "Address -> Order");
    }

    @Test
    void scan_withRelationsInConfiguration_findsThemAndTheRightClass() throws IOException {
        createFile("src/ClientApp/Models/Order.cs", "public class Order { public string Screen { get; set; } public string Color { get; set; } }");
        createFile("src/Shop.Domain/Order.cs", """
            public class Order { public int? PaymentId { get; private set; } public Buyer Buyer { get; } }
            """);
        createFile("src/Shop.Domain/Payment.cs", "public class Payment { public int Id { get; set; } }");
        createFile("src/Shop.Domain/Buyer.cs", "public class Buyer { public int Id { get; set; } public List<Payment> Payments { get; } public List<Tag> Tags { get; } }");
        createFile("src/Shop.Domain/Tag.cs", "public class Tag { public int Id { get; set; } public List<Buyer> Buyers { get; } }");
        createFile("src/Shop.Data/ShopContext.cs", """
            public class ShopContext : DbContext
            {
                public DbSet<Order> Orders { get; set; }
                public DbSet<Payment> Payments { get; set; }
                public DbSet<Buyer> Buyers { get; set; }
            }
            """);
        createFile("src/Shop.Data/Configurations.cs", """
            class OrderConfiguration : IEntityTypeConfiguration<Order>
            {
                public void Configure(EntityTypeBuilder<Order> builder)
                {
                    builder.HasOne<Payment>()
                        .WithMany()
                        .HasForeignKey(o => o.PaymentId);
                    builder.HasOne(o => o.Buyer).WithMany();
                    // builder.HasOne<Tag>().WithMany();
                }
            }
            class BuyerConfiguration : IEntityTypeConfiguration<Buyer>
            {
                public void Configure(EntityTypeBuilder<Buyer> builder)
                {
                    builder.HasMany(b => b.Payments).WithOne();
                }
            }
            """);

        ScanResult result = scanner.scan(context);

        assertThat(result.dataEntities()).filteredOn(e -> e.componentId().equals("Order")).singleElement()
            .satisfies(order -> assertThat(order.fields()).extracting(DataEntity.Field::name).contains("PaymentId").doesNotContain("Screen"));
        assertThat(result.relationships()).extracting(rel -> rel.sourceId() + " -> " + rel.targetId())
            .contains("Order -> Payment", "Order -> Buyer", "Payment -> Buyer").doesNotContain("Order -> Tag", "Buyer -> Payment").doesNotHaveDuplicates();
    }
}
