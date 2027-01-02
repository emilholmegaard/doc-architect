package com.docarchitect.core.scanner.impl.go;

import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.ScannerTestBase;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Functional tests for {@link GoMongoScanner}.
 */
class GoMongoScannerTest extends ScannerTestBase {

    private final GoMongoScanner scanner = new GoMongoScanner();

    @Test
    void scan_withMgo_findsCollectionsWithFieldsOfEmbeddedStructs() throws IOException {
        createFile("user/users/types.go", """
            package users

            type Person struct {
                Name   string `json:"name" bson:"name"`
                Email  string `bson:"email,omitempty"`
                Cards  []Card `json:"-" bson:"-"`
            }

            type Card struct {
                Number string `bson:"number"`
            }
            """);
        createFile("user/db/mongo.go", """
            package db

            import (
                "example.com/user/users"
                "gopkg.in/mgo.v2"
                "gopkg.in/mgo.v2/bson"
            )

            type MongoPerson struct {
                users.Person `bson:",inline"`
                ID      bson.ObjectId   `bson:"_id"`
                CardIDs []bson.ObjectId `bson:"cards"`
            }

            type MongoCard struct {
                users.Card `bson:",inline"`
                ID bson.ObjectId `bson:"_id"`
            }

            func (m *Mongo) Customers() []MongoPerson {
                // s.DB("").C("old")
                c := s.DB("").C("customers")
                var found []MongoPerson
                return found
            }

            func (m *Mongo) Card(id string) MongoCard {
                c := s.DB("").C("cards")
                return MongoCard{}
            }
            """);

        ScanResult result = scanner.scan(context);

        assertThat(tables(result)).containsExactly(
            "cards [_id] _id bson.ObjectId, number string",
            "customers [_id] _id bson.ObjectId, cards []bson.ObjectId, name string, email string?");
        assertThat(result.relationships()).extracting(Relationship::sourceId, Relationship::targetId, Relationship::description)
            .containsExactly(org.assertj.core.groups.Tuple.tuple("customers", "cards", "Foreign key: customers.cards -> cards"));
    }

    @Test
    void scan_withOfficialDriver_readsConstantsAndTheNearestStruct() throws IOException {
        createFile("shop/store.go", """
            package shop

            import "go.mongodb.org/mongo-driver/mongo"

            const (
                orders = "orders"
                other  = "unused"
            )

            type Order struct {
                ID         primitive.ObjectID  `bson:"_id,omitempty"`
                CustomerID primitive.ObjectID  `bson:"customer_id"`
                Total      *float64
            }

            func Connect(db *mongo.Database) {
                a := db.Collection(orders)
                b := db.Collection("customers", options.Collection())
                c := db.Collection(nameOfTenant)
            }
            """);
        createFile("admin/order.go", "package admin\n\ntype Order struct {\n    Wrong string `bson:\"wrong\"`\n}\n");

        ScanResult result = scanner.scan(context);

        assertThat(tables(result)).containsExactly("customers [null] ",
            "orders [_id] _id primitive.ObjectID?, customer_id primitive.ObjectID, total *float64?");
        assertThat(result.relationships()).extracting(Relationship::targetId).containsExactly("customers");
    }

    @Test
    void scan_withoutMongo_findsNothing() throws IOException {
        createFile("gallery.go", "package main\n\nfunc main() {\n    client.Collection(\"photos\")\n}\n");
        createFile("store_test.go", "package main\n\nimport \"go.mongodb.org/mongo-driver/mongo\"\n\nvar c = db.Collection(\"fake\")\n");
        createFile("testdata/store.go", "package main\n\nimport \"go.mongodb.org/mongo-driver/mongo\"\n\nvar c = db.Collection(\"fake\")\n");

        assertThat(scanner.appliesTo(context)).isTrue();
        assertThat(scanner.scan(context).dataEntities()).isEmpty();
    }

    private static List<String> tables(ScanResult result) {
        return result.dataEntities().stream().map(table -> table.name() + " [" + table.primaryKey() + "] " + table.fields().stream()
            .map(GoMongoScannerTest::describe).collect(Collectors.joining(", "))).toList();
    }

    private static String describe(DataEntity.Field field) {
        return field.name() + " " + field.dataType() + (field.nullable() ? "?" : "");
    }
}
