package com.docarchitect.core.scanner.impl;

import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.Scanner;
import com.docarchitect.core.scanner.ScannerTestBase;
import com.docarchitect.core.scanner.impl.dotnet.EntityFrameworkScanner;
import com.docarchitect.core.scanner.impl.dotnet.MongoCollectionScanner;
import com.docarchitect.core.scanner.impl.go.EntSchemaScanner;
import com.docarchitect.core.scanner.impl.go.GoStructScanner;
import com.docarchitect.core.scanner.impl.java.JpaEntityScanner;
import com.docarchitect.core.scanner.impl.java.MongoDbScanner;
import com.docarchitect.core.scanner.impl.javascript.KnexMigrationScanner;
import com.docarchitect.core.scanner.impl.javascript.MongooseScanner;
import com.docarchitect.core.scanner.impl.javascript.PrismaSchemaScanner;
import com.docarchitect.core.scanner.impl.javascript.SequelizeScanner;
import com.docarchitect.core.scanner.impl.javascript.TypeScriptEntityScanner;
import com.docarchitect.core.scanner.impl.php.LaravelMigrationScanner;
import com.docarchitect.core.scanner.impl.python.AlembicMigrationScanner;
import com.docarchitect.core.scanner.impl.python.DjangoOrmScanner;
import com.docarchitect.core.scanner.impl.python.PyMongoScanner;
import com.docarchitect.core.scanner.impl.python.PythonModelScanner;
import com.docarchitect.core.scanner.impl.python.SqlAlchemyScanner;
import com.docarchitect.core.scanner.impl.ruby.RailsSchemaScanner;
import com.docarchitect.core.scanner.impl.schema.SqlMigrationScanner;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Checks that the data model has the same depth for every technology: columns, keys, nested documents, indexes and references.
 */
class DataModelTest extends ScannerTestBase {

    /** Writes a model as text, so a test shows all of it: {@code orders(id!, user_id, items{sku}) unique[email] index[user_id]}. */
    private List<String> scan(Scanner scanner) {
        ScanResult result = scanner.scan(context);
        assertThat(result.success()).isTrue();
        return Stream.concat(result.dataEntities().stream().map(DataModelTest::text), result.relationships().stream()
            .map(link -> link.sourceId() + " -> " + link.targetId())).toList();
    }

    private static String text(DataEntity table) {
        List<String> keys = table.primaryKey() == null ? List.of() : List.of(table.primaryKey().split(", "));
        return table.name() + "(" + table.fields().stream().map(field -> text(field) + (keys.contains(field.name()) ? "!" : "")).collect(Collectors.joining(", ")) + ")"
            + table.indexes().stream().map(index -> (index.unique() ? " unique" : " index") + index.fields().toString().replace(" ", "")).collect(Collectors.joining());
    }

    private static String text(DataEntity.Field field) {
        return field.name() + (field.fields().isEmpty() ? "" : field.fields().stream().map(DataModelTest::text).collect(Collectors.joining(", ", "{", "}")));
    }

    @Test
    void mongoose_withSchemasInTwoFiles_readsNestedDocumentsAndReferences() throws IOException {
        createFile("models/order.js", """
            const mongoose = require('mongoose');
            const { Schema } = mongoose;
            const itemSchema = new Schema({ sku: String, qty: { type: Number, required: true } });
            const orderSchema = new Schema({
              number: { type: String, required: true, unique: true }, // from the shop
              customer: { type: Schema.Types.ObjectId, ref: 'Customer' },
              items: [itemSchema],
              address: { street: String, city: String },
              tags: [{ type: String, index: true }]
            });
            orderSchema.index({ customer: 1, number: -1 });
            module.exports = mongoose.model('Order', orderSchema);
            """);
        createFile("models/customer.js", """
            const mongoose = require('mongoose');
            const schema = new mongoose.Schema({ name: String }, { timestamps: true });
            module.exports = mongoose.model('Customer', schema, 'clients');
            """);

        assertThat(scan(new MongooseScanner())).containsExactlyInAnyOrder(
            "orders(_id!, number, customer, items{sku, qty}, address{street, city}, tags) unique[number] index[tags] index[customer,number]",
            "clients(_id!, name, createdAt, updatedAt)", "orders -> clients");
    }

    @Test
    void sequelize_withDefineAndInit_readsReferencesFromBothSides() throws IOException {
        createFile("models/user.js", """
            module.exports = (sequelize, DataTypes) => {
              const User = sequelize.define('User', { email: { type: DataTypes.STRING, unique: true } }, { timestamps: false });
              User.associate = models => { User.hasMany(models.Order, { foreignKey: 'buyerId' }); };
              return User;
            };
            """);
        createFile("models/order.js", """
            const { Model, DataTypes } = require('sequelize');
            class Order extends Model {}
            Order.init({ id: { type: DataTypes.INTEGER, primaryKey: true }, buyerId: DataTypes.INTEGER, note: { type: DataTypes.TEXT, field: 'remark' } },
              { sequelize, modelName: 'Order', tableName: 'orders', underscored: true, indexes: [{ fields: ['buyerId'] }] });
            Order.belongsToMany(Product, { through: 'order_products' });
            class Product extends Model {}
            Product.init({ name: DataTypes.STRING }, { sequelize, timestamps: false });
            """);

        assertThat(scan(new SequelizeScanner())).containsExactlyInAnyOrder("Users(email, id!) unique[email]",
            "orders(id!, buyerId, remark, created_at, updated_at) index[buyerId]", "Products(name, id!)", "order_products()",
            "orders -> Users", "order_products -> orders");
    }

    @Test
    void knex_withSeveralMigrations_returnsTheTablesThatAreLeft() throws IOException {
        createFile("migrations/001_init.js", """
            exports.up = function (knex) {
              return knex.schema.createTable('users', t => { t.increments('id'); t.string('email').notNullable().unique(); t.text('old'); })
                .createTable('orders', function (table) {
                  table.increments();
                  table.integer('user_id').unsigned().references('id').inTable('users').onDelete('CASCADE');
                  table.timestamps();
                  table.index(['user_id', 'created_at']);
                });
            };
            exports.down = knex => knex.schema.dropTable('orders').dropTable('users');
            """);
        createFile("migrations/002_change.js", """
            exports.up = async knex => {
              await knex.schema.alterTable('users', t => { t.dropColumn('old'); t.renameColumn('email', 'mail'); t.uuid('team').references('teams.id'); });
              await knex.schema.createTable('teams', t => { t.uuid('id').primary(); });
            };
            exports.down = async () => {};
            """);

        assertThat(scan(new KnexMigrationScanner())).contains("orders(id!, user_id, created_at, updated_at) index[user_id,created_at]", "teams(id!)",
            "orders -> users", "users -> teams").anyMatch(table -> table.startsWith("users(id!, mail, team)"));
    }

    @Test
    void alembic_withRevisionsOutOfOrder_followsTheChain() throws IOException {
        createFile("migrations/versions/b_first.py", """
            from alembic import op
            import sqlalchemy as sa
            revision = 'b1'
            down_revision = None
            def upgrade():
                op.create_table('users', sa.Column('id', sa.Integer(), nullable=False), sa.Column('mail', sa.String(50)),
                    sa.PrimaryKeyConstraint('id'), sa.UniqueConstraint('mail'))
                op.create_table('orders', sa.Column('id', sa.Integer(), primary_key=True))
            def downgrade():
                op.drop_table('orders')
            """);
        createFile("migrations/versions/a_second.py", """
            from alembic import op
            import sqlalchemy as sa
            revision: str = 'a2'
            down_revision: str = 'b1'
            def upgrade() -> None:
                op.add_column('orders', sa.Column('user_id', sa.Integer()))
                op.create_foreign_key('fk', 'orders', 'users', ['user_id'], ['id'])
                op.create_index(op.f('ix_orders'), 'orders', ['user_id'], unique=False)
                with op.batch_alter_table('users') as batch_op:
                    batch_op.add_column(sa.Column('name', sa.String()))
            def downgrade() -> None:
                op.drop_column('orders', 'user_id')
            """);

        assertThat(scan(new AlembicMigrationScanner())).containsExactlyInAnyOrder("users(id!, mail, name) unique[mail]",
            "orders(id!, user_id) index[user_id]", "orders -> users");
    }

    @Test
    void pythonModels_withDocuments_readsNestedOnesAndLinks() throws IOException {
        createFile("shop/models.py", """
            from mongoengine import Document, EmbeddedDocument, StringField, ReferenceField, ListField, EmbeddedDocumentField
            class Customer(Document):
                email = StringField(required=True, unique=True)
            class Item(EmbeddedDocument):
                sku = StringField()
            class Order(Document):
                meta = {'collection': 'shop_orders', 'indexes': ['customer']}
                customer = ReferenceField(Customer)
                items = ListField(EmbeddedDocumentField(Item))
            """);
        createFile("stock/models.py", """
            from beanie import Document, Link, Indexed
            from pydantic import BaseModel
            class Place(BaseModel):
                city: str
            class Shelf(Document):
                code: Indexed(str, unique=True)
                place: Place
                class Settings:
                    name = "shelves"
            class Box(Document):
                shelf: Link[Shelf]
            """);

        assertThat(scan(new PythonModelScanner())).containsExactlyInAnyOrder("customer(email, _id!) unique[email]",
            "shop_orders(customer, items{sku}, _id!) index[customer]", "shelves(code, place{city}, _id!) unique[code]", "Box(shelf, _id!)",
            "shop_orders -> customer", "Box -> shelves");
    }

    @Test
    void pythonModels_withTables_readsForeignKeys() throws IOException {
        createFile("blog/models.py", """
            from peewee import Model, CharField, ForeignKeyField, SqliteDatabase
            db = SqliteDatabase('x.db')
            class BaseModel(Model):
                class Meta:
                    database = db
            class User(BaseModel):
                email = CharField(unique=True)
            class Tweet(BaseModel):
                user = ForeignKeyField(User, backref='tweets')
            """);
        createFile("game/models.py", """
            from tortoise import fields
            from tortoise.models import Model
            class Team(Model):
                key = fields.IntField(pk=True)
            class Player(Model):
                id = fields.IntField(pk=True)
                team = fields.ForeignKeyField("models.Team", related_name="players")
            """);

        assertThat(scan(new PythonModelScanner())).containsExactlyInAnyOrder("user(email, id!) unique[email]", "tweet(user_id, id!)",
            "team(key!)", "player(id!, team_id)", "tweet -> user", "player -> team");
    }

    @Test
    void pyMongo_withoutSchema_returnsTheFieldsThatTheCodeUses() throws IOException {
        createFile("app.py", """
            from pymongo import MongoClient
            db = MongoClient("mongodb://db")["shop"]
            orders = db["orders"]
            def add(customer): orders.insert_one({"customer": customer, "status": "new"})
            def pay(id): db.orders.update_one({"_id": id}, {"$set": {"paid": True}})
            db.orders.create_index([("customer", 1)], unique=True)
            """);

        assertThat(scan(new PyMongoScanner())).containsExactly("orders(customer, status, _id!, paid) unique[customer]");
    }

    @Test
    void ent_withEdges_putsTheKeyInTheRightTable() throws IOException {
        createFile("ent/schema/schema.go", """
            package schema
            import ("entgo.io/ent"; "entgo.io/ent/schema/edge"; "entgo.io/ent/schema/field"; "entgo.io/ent/schema/index")
            type User struct { ent.Schema }
            func (User) Fields() []ent.Field { return []ent.Field{ field.String("email").Unique(), field.Int("age").Optional() } }
            func (User) Edges() []ent.Edge { return []ent.Edge{ edge.To("orders", Order.Type), edge.To("groups", Group.Type) } }
            type Order struct { ent.Schema }
            func (Order) Fields() []ent.Field { return []ent.Field{ field.Float("total") } }
            func (Order) Edges() []ent.Edge { return []ent.Edge{ edge.From("user", User.Type).Ref("orders").Unique() } }
            func (Order) Indexes() []ent.Index { return []ent.Index{ index.Fields("total") } }
            type Group struct { ent.Schema }
            func (Group) Edges() []ent.Edge { return []ent.Edge{ edge.From("users", User.Type).Ref("groups") } }
            """);

        assertThat(scan(new EntSchemaScanner())).containsExactlyInAnyOrder("users(id!, email, age) unique[email]", "orders(id!, total) index[total]",
            "groups(id!)", "user_groups()", "orders -> users", "user_groups -> groups", "user_groups -> users");
    }

    @Test
    void gorm_withListOfOthers_findsTheKeyInTheOtherTable() throws IOException {
        createFile("go.mod", "module shop\nrequire gorm.io/gorm v1.25.0\n");
        createFile("models.go", """
            package models
            import "gorm.io/gorm"
            type User struct {
            	gorm.Model
            	Email  string `gorm:"uniqueIndex"`
            	Orders []Order
            }
            type Order struct {
            	gorm.Model
            	UserID uint `gorm:"index:idx_user_total"`
            	Total  float64 `gorm:"index:idx_user_total"`
            	Note   string
            }
            """);

        assertThat(scan(new GoStructScanner())).containsExactlyInAnyOrder("user(email, id!, created_at, updated_at, deleted_at) unique[email]",
            "order(user_id, total, note, id!, created_at, updated_at, deleted_at) index[user_id,total]", "order -> user");
    }

    @Test
    void csharpMongo_withNamedCollections_readsTheirClasses() throws IOException {
        createFile("Store.cs", """
            using MongoDB.Driver;
            public class Order { [BsonId] public ObjectId Key { get; set; } [BsonElement("customer_id")] public ObjectId CustomerId { get; set; }
              public List<Line> Lines { get; set; } [BsonIgnore] public string Label { get; set; } }
            public class Line { public string Sku { get; set; } }
            public class Customer { public ObjectId Id { get; set; } }
            public class Store { const string Name = "customers";
              public Store(IMongoDatabase db) { _orders = db.GetCollection<Order>("orders"); _customers = db.GetCollection<Customer>(Name); } }
            """);

        assertThat(scan(new MongoCollectionScanner())).containsExactlyInAnyOrder("orders(_id!, customer_id, Lines{Sku})", "customers(_id!)", "orders -> customers");
    }

    @Test
    void entityFramework_withSnapshot_readsTheDatabaseAsItIs() throws IOException {
        createFile("Data/ShopContext.cs", """
            using Microsoft.EntityFrameworkCore;
            public class ShopContext : DbContext
            {
                public DbSet<Order> Orders { get; set; }
            }
            public class Order
            {
                public int Id { get; set; }
            }
            """);
        createFile("Data/Migrations/ShopContextModelSnapshot.cs", """
            [DbContext(typeof(ShopContext))]
            partial class ShopContextModelSnapshot : ModelSnapshot
            {
                protected override void BuildModel(ModelBuilder modelBuilder)
                {
                    modelBuilder.Entity("Shop.Buyer", b =>
                        {
                            b.Property<int>("Id").ValueGeneratedOnAdd().HasColumnType("integer");
                            b.Property<string>("Mail").IsRequired().HasColumnType("text").HasColumnName("email");
                            b.HasKey("Id");
                            b.HasIndex("Mail").IsUnique();
                            b.ToTable("buyers", "shop");
                        });
                    modelBuilder.Entity("Shop.VipBuyer", b =>
                        {
                            b.HasBaseType("Shop.Buyer");
                            b.Property<int>("Level").HasColumnType("integer");
                        });
                    modelBuilder.Entity("Shop.Order", b =>
                        {
                            b.Property<int>("Id").HasColumnType("integer");
                            b.Property<int?>("BuyerId").HasColumnType("integer");
                            b.HasKey("Id");
                            b.HasIndex("BuyerId");
                            b.ToTable("orders", (string)null);
                        });
                    modelBuilder.Entity("Shop.Summary", b =>
                        {
                            b.Property<int>("Total").HasColumnType("integer");
                            b.ToView("summary");
                        });
                    modelBuilder.Entity("Shop.Order", b =>
                        {
                            b.HasOne("Shop.Buyer", "Buyer").WithMany("Orders").HasForeignKey("BuyerId");
                            b.OwnsOne("Shop.Address", "Address", b1 =>
                                {
                                    b1.Property<int>("OrderId").HasColumnType("integer");
                                    b1.Property<string>("City").HasColumnType("text");
                                    b1.HasKey("OrderId");
                                    b1.ToTable("orders");
                                    b1.WithOwner().HasForeignKey("OrderId");
                                });
                            b.OwnsMany("Shop.Line", "Lines", b1 =>
                                {
                                    b1.Property<int>("OrderId").HasColumnType("integer");
                                    b1.Property<int>("Id").HasColumnType("integer");
                                    b1.HasKey("OrderId", "Id");
                                    b1.ToTable("lines");
                                });
                        });
                }
            }
            """);

        assertThat(scan(new EntityFrameworkScanner())).containsExactlyInAnyOrder("buyers(Id!, email, Level) unique[email]",
            "orders(Id!, BuyerId, Address_City) index[BuyerId]", "lines(OrderId!, Id!)", "Order -> Buyer", "Line -> Order");
    }

    @Test
    void entityFramework_withoutSnapshot_readsOwnedTypesAndIndexes() throws IOException {
        createFile("ShopContext.cs", """
            using Microsoft.EntityFrameworkCore;
            [Index(nameof(Number), IsUnique = true)]
            public class Order
            {
                public int Id { get; set; }
                public string Number { get; set; }
                public Address Address { get; set; }
            }
            public class Address
            {
                public string City { get; set; }
            }
            public class ShopContext : DbContext
            {
                public DbSet<Order> Orders { get; set; }
                protected override void OnModelCreating(ModelBuilder b)
                {
                    b.Entity<Order>().HasIndex(o => new { o.Number, o.Id });
                }
            }
            """);

        assertThat(scan(new EntityFrameworkScanner())).singleElement().asString().startsWith("Orders(Id!, Number, Address{City})")
            .contains("unique[Number]", "index[Number,Id]");
    }

    @Test
    void jpa_withEmbeddedAndJoinColumn_readsColumnsOfTheTable() throws IOException {
        createFile("a/Order.java", """
            package a;
            import jakarta.persistence.*;
            @Entity @Table(name = "orders", indexes = @Index(columnList = "customer_id, created_at"), uniqueConstraints = @UniqueConstraint(columnNames = "number"))
            public class Order {
                @Id private Long id;
                @Column(name = "order_number") private String number;
                @Embedded private Address address;
                @ManyToOne @JoinColumn(name = "customer_id") private Customer customer;
                @Transient private String label;
            }
            """);
        createFile("a/Address.java", "package a; import jakarta.persistence.*; @Embeddable public class Address { private String city; }");
        createFile("a/Customer.java", "package a; import jakarta.persistence.*; @Entity public class Customer { @Id private Long id; }");

        assertThat(scan(new JpaEntityScanner())).containsExactlyInAnyOrder(
            "orders(id!, order_number, address{city}, customer_id) index[customer_id,created_at] unique[number]", "customer(id!)", "a.Order -> Customer");
    }

    @Test
    void javaMongo_withPlainClasses_readsWhatIsInsideADocument() throws IOException {
        createFile("a/PurchaseOrder.java", """
            package a;
            import org.springframework.data.mongodb.core.mapping.*;
            @Document @CompoundIndex(def = "{'customerId': 1, 'createdAt': -1}")
            public class PurchaseOrder { @Id private String id; @Indexed(unique = true) private String number; private List<Line> lines; }
            """);
        createFile("a/Line.java", "package a; public class Line { private String sku; private Price price; }");
        createFile("a/Price.java", "package a; public class Price { private int amount; }");

        assertThat(scan(new MongoDbScanner())).containsExactly("purchaseOrder(id!, number, lines{sku, price{amount}}) index[customerId,createdAt] unique[number]");
    }

    @Test
    void schemas_withIndexes_returnThem() throws IOException {
        createFile("prisma/schema.prisma", """
            model Order {
              id     Int @id
              userId Int
              code   String @unique
              @@index([userId, code])
            }
            """);
        createFile("db/schema.rb", """
            ActiveRecord::Schema.define(version: 1) do
              create_table "orders" do |t|
                t.string "code"
                t.index ["code"], name: "index_orders_on_code", unique: true
              end
            end
            """);
        createFile("src/order.entity.ts", """
            @Entity('orders')
            @Index(['user', 'createdAt'])
            export class Order { @PrimaryGeneratedColumn() id: number; @Column({ unique: true }) code: string; }
            """);
        createFile("src/schema.ts", """
            import { pgTable } from 'drizzle-orm/pg-core';
            export const users = pgTable('users', { id: serial('id').primaryKey(), email: text('email') }, (t) => [uniqueIndex('ix').on(t.email)]);
            """);

        assertThat(scan(new PrismaSchemaScanner())).containsExactly("Order(id!, userId, code) unique[code] index[userId,code]");
        assertThat(scan(new RailsSchemaScanner())).containsExactly("orders(id!, code) unique[code]");
        assertThat(scan(new TypeScriptEntityScanner())).containsExactlyInAnyOrder("orders(id!, code) index[user,createdAt] unique[code]",
            "users(id!, email) unique[email]");
    }

    @Test
    void pythonOrms_withIndexes_returnThem() throws IOException {
        createFile("shop/models.py", """
            from django.db import models
            class Customer(models.Model):
                email = models.EmailField(unique=True)
            class Order(models.Model):
                customer = models.ForeignKey(Customer, on_delete=models.CASCADE)
                code = models.CharField(max_length=20, db_index=True)
                class Meta:
                    unique_together = (("customer", "code"),)
                    constraints = [models.UniqueConstraint(fields=["code"], name="c")]
            """);
        createFile("stock/tables.py", """
            from sqlalchemy import Column, Integer, String, ForeignKey
            from sqlalchemy.orm import declarative_base
            Base = declarative_base()
            class Shelf(Base):
                __tablename__ = "shelves"
                id = Column(Integer, primary_key=True)
                code = Column(String, unique=True)
            """);

        assertThat(scan(new DjangoOrmScanner())).containsExactlyInAnyOrder("customer(id!, email) unique[email]",
            "order(id!, customer_id, code) index[customer_id] index[code] unique[code] unique[customer_id,code]", "Order -> Customer");
        assertThat(scan(new SqlAlchemyScanner())).containsExactly("shelves(id!, code) unique[code]");
    }

    @Test
    void sql_withIndexesInAllForms_returnsThemAndTheFile() throws IOException {
        createFile("migrations/V1__init.sql", """
            CREATE TABLE orders (id INT PRIMARY KEY, code TEXT UNIQUE, a INT, b INT, CONSTRAINT u UNIQUE (a, b), KEY ix (b));
            CREATE INDEX CONCURRENTLY IF NOT EXISTS ix_a ON public.orders USING btree (a DESC, lower(code));
            CREATE UNIQUE INDEX ON orders (b);
            """);
        createFile("database/migrations/2024_01_01_000000_create.php", """
            <?php
            return new class extends Migration { public function up(): void {
             Schema::create('users', function (Blueprint $table) { $table->id(); $table->string('email')->unique(); $table->integer('team')->index(); $table->index(['team', 'email']); });
            }};
            """);

        assertThat(scan(new SqlMigrationScanner())).containsExactly("orders(id!, code, a, b) unique[code] unique[a,b] index[b] index[a,code] unique[b]");
        assertThat(new SqlMigrationScanner().scan(context).dataEntities()).singleElement()
            .satisfies(table -> assertThat(table.source()).isEqualTo("migrations/V1__init.sql"));
        assertThat(scan(new LaravelMigrationScanner())).containsExactly("users(id!, email, team) unique[email] index[team] index[team,email]");
    }
}
