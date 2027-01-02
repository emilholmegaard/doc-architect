package com.docarchitect.core.scanner.impl.rust;

import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.ScannerTestBase;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests for the Rust scanners.
 */
class RustScannersTest extends ScannerTestBase {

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
    void api_withActix_followsNestedScopes() throws IOException {
        createFile("src/routes.rs", """
            use actix_web::web::*;
            fn config(cfg: &mut ServiceConfig, name: &'static str) {
              cfg.service(
                scope("/api/v4")
                  .wrap(limit('/'))
                  .service(scope("/site").route("", get().to(get_site)).route("/icon", post().to(icon)))
                  .service(resource("/search").wrap(x()).route(get().to(search)))
                  // .route("/old", get().to(old))
                  .route("/modlog", get().to(log)),
              );
              cfg.route("/health", web::get().to(health));
            }
            #[delete("/users/{id}")]
            pub async fn remove(id: Path<i32>) {}
            """);

        assertThat(routes(new RustApiScanner().scan(context))).containsExactly("GET /api/v4/site", "POST /api/v4/site/icon",
            "GET /api/v4/search", "GET /api/v4/modlog", "GET /health", "DELETE /users/{id}");
    }

    @Test
    void api_withAxum_followsNestedRouters() throws IOException {
        createFile("src/main.rs", """
            use axum::{routing::get, Router};
            fn app() -> Router {
                Router::new()
                    .nest("/api", Router::new().route("/users", get(list).post(create)))
                    .route("/", get(root))
            }
            """);

        assertThat(routes(new RustApiScanner().scan(context))).containsExactly("GET /api/users", "POST /api/users", "GET /");
    }

    @Test
    void diesel_withJoins_returnsTables() throws IOException {
        createFile("src/schema.rs", """
            diesel::table! {
                use diesel::sql_types::*;
                /// People
                person (id) {
                    id -> Int4,
                    #[max_length = 20]
                    name -> Nullable<Varchar>,
                }
            }
            diesel::table! { member (person_id, team_id) {
                    person_id -> Int4,
                    team_id -> Int4,
            } }
            diesel::joinable!(member -> person (person_id));
            """);

        ScanResult result = new DieselSchemaScanner().scan(context);

        assertThat(tables(result)).containsExactly("person [id] id:Int4, name:Varchar?",
            "member [person_id, team_id] person_id:Int4, team_id:Int4");
        assertThat(keys(result)).containsExactly("Foreign key: member.person_id -> person");
    }

    @Test
    void cargo_withWorkspace_returnsVersionsAndDatabases() throws IOException {
        createFile("Cargo.toml", """
            [workspace]
            members = ["api"]
            [workspace.dependencies]
            diesel = { version = "2.2", features = [
              "postgres",
              "chrono",
            ] }
            """);
        createFile("api/Cargo.toml", """
            [package]
            name = "api" # the service
            version = "0.1.0"
            [dependencies]
            diesel.workspace = true
            web = { package = "actix-web", version = "4" }
            [dev-dependencies]
            insta = "1"
            [dependencies.redis]
            version = "0.27"
            """);

        ScanResult result = new CargoDependencyScanner().scan(context);

        assertThat(result.components()).extracting(component -> component.name()).containsExactly("api");
        assertThat(result.dependencies()).extracting(d -> d.groupId() + "/" + d.artifactId() + ":" + d.version() + " " + d.scope())
            .containsExactlyInAnyOrder("crates.io/diesel:2.2 compile", "crates.io/diesel/postgres:2.2 compile",
                "crates.io/actix-web:4 compile", "crates.io/insta:1 test", "crates.io/redis:0.27 compile");
    }
}
