package com.docarchitect.core.scanner.impl.elixir;

import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.ScannerTestBase;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests for the Elixir scanners.
 */
class ElixirScannersTest extends ScannerTestBase {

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
    void phoenix_withScopesAndResources_returnsFullPaths() throws IOException {
        createFile("lib/web/router.ex", """
            defmodule Shop.Web.Router do
              use Phoenix.Router
              pipeline :api do
                plug :accepts, ["json"]
              end
              scope "/api", Shop.Web do
                pipe_through :api
                scope "/v1" do
                  get "/health", HealthController, :show
                  # get "/old", OldController, :show
                end
                resources "/users", UserController, only: [:index, :show] do
                  post "/block", UserController, :block
                end
              end
              live "/", HomeLive, :index
              forward "/flags", Flags.Router
            end
            """);

        assertThat(routes(new PhoenixApiScanner().scan(context))).containsExactly("GET /api/v1/health", "GET /api/users",
            "GET /api/users/:id", "POST /api/users/:id/block", "GET /", "* /flags");
    }

    @Test
    void ecto_withAssociations_returnsTables() throws IOException {
        createFile("lib/team.ex", "defmodule Shop.Team do\n  schema \"teams\" do\n    field :name, :string\n    timestamps()\n  end\nend");
        createFile("lib/member.ex", """
            defmodule Shop.Member do
              @primary_key {:code, :binary_id, autogenerate: true}
              schema "members" do
                field :role, Ecto.Enum, values: [:admin]
                embeds_one :settings, Settings
                belongs_to :team, Shop.Team
                belongs_to :boss, Member, foreign_key: :boss_code
              end
            end
            """);

        ScanResult result = new EctoSchemaScanner().scan(context);

        assertThat(tables(result)).containsExactlyInAnyOrder("teams [id] id::id, name:string?, inserted_at:naive_datetime, updated_at:naive_datetime",
            "members [code] code::binary_id, role:Ecto.Enum?, settings:embedded?, team_id:reference?, boss_code:reference?");
        assertThat(keys(result)).containsExactlyInAnyOrder("Foreign key: members.team_id -> teams",
            "Foreign key: members.boss_code -> members");
    }

    @Test
    void mix_withDependencies_returnsApplication() throws IOException {
        createFile("mix.exs", """
            defmodule Shop.MixProject do
              def project, do: [app: :shop]
              def application, do: [mod: {Shop.Application, []}]
              defp deps do
                [
                  {:phoenix, "~> 1.7"},
                  {:postgrex, ">= 0.0.0"},
                  {:credo, "~> 1.0", only: [:dev, :test]}
                ]
              end
            end
            """);

        ScanResult result = new MixDependencyScanner().scan(context);

        assertThat(result.dependencies()).extracting(d -> d.artifactId() + ":" + d.version() + " " + d.scope())
            .containsExactly("phoenix:~> 1.7 compile", "postgrex:>= 0.0.0 compile", "credo:~> 1.0 test");
        assertThat(new ElixirServiceScanner().scan(context).deployment().evidence()).hasSize(1);
    }
}
