package com.docarchitect.core.scanner.impl.python;

import com.docarchitect.core.model.ApiEndpoint;
import com.docarchitect.core.model.ApiType;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.ScannerTestBase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.Assertions.tuple;

/**
 * Functional tests for {@link FastAPIScanner}.
 *
 * <p>These tests validate the scanner's ability to:
 * <ul>
 *   <li>Parse FastAPI route decorators using regex patterns</li>
 *   <li>Extract HTTP methods (GET, POST, PUT, DELETE, PATCH)</li>
 *   <li>Extract path parameters from routes</li>
 *   <li>Detect Query parameters</li>
 *   <li>Detect request body parameters</li>
 *   <li>Handle both @app and @router decorators</li>
 * </ul>
 *
 * @see FastAPIScanner
 * @since 1.0.0
 */
class FastAPIScannerTest extends ScannerTestBase {

    private FastAPIScanner scanner;

    @BeforeEach
    void setUpScanner() {
        scanner = new FastAPIScanner();
    }

    @Test
    void scan_withSimpleGetEndpoint_extractsEndpoint() throws IOException {
        // Given: A simple FastAPI GET endpoint
        createFile("app/main.py", """
            from fastapi import FastAPI

            app = FastAPI()

            @app.get("/users")
            def get_users():
                return []
            """);

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should extract GET endpoint
        assertThat(result.success()).isTrue();
        assertThat(result.apiEndpoints()).hasSize(1);

        ApiEndpoint endpoint = result.apiEndpoints().get(0);
        assertThat(endpoint.type()).isEqualTo(ApiType.REST);
        assertThat(endpoint.path()).isEqualTo("/users");
        assertThat(endpoint.method()).isEqualTo("GET");
    }

    @Test
    void scan_withPathParameter_extractsParameter() throws IOException {
        // Given: FastAPI endpoint with path parameter
        createFile("app/users.py", """
            from fastapi import FastAPI

            app = FastAPI()

            @app.get("/users/{user_id}")
            def get_user(user_id: int):
                return {"id": user_id}
            """);

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should extract path parameter
        assertThat(result.success()).isTrue();
        assertThat(result.apiEndpoints()).hasSize(1);

        ApiEndpoint endpoint = result.apiEndpoints().get(0);
        assertThat(endpoint.path()).isEqualTo("/users/{user_id}");
        assertThat(endpoint.requestSchema()).contains("user_id");
    }

    @Test
    void scan_withMultipleHttpMethods_extractsAll() throws IOException {
        // Given: FastAPI file with multiple HTTP methods
        createFile("app/items.py", """
            from fastapi import FastAPI

            app = FastAPI()

            @app.get("/items")
            def get_items():
                return []

            @app.post("/items")
            def create_item(item: dict):
                return item

            @app.put("/items/{item_id}")
            def update_item(item_id: int, item: dict):
                return item

            @app.delete("/items/{item_id}")
            def delete_item(item_id: int):
                return {"deleted": item_id}

            @app.patch("/items/{item_id}")
            def patch_item(item_id: int):
                return {"patched": item_id}
            """);

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should extract all 5 endpoints
        assertThat(result.success()).isTrue();
        assertThat(result.apiEndpoints()).hasSize(5);

        assertThat(result.apiEndpoints())
            .extracting(ApiEndpoint::method)
            .containsExactlyInAnyOrder("GET", "POST", "PUT", "DELETE", "PATCH");
    }

    @Test
    void scan_withRouter_extractsEndpoints() throws IOException {
        // Given: FastAPI using APIRouter
        createFile("app/routers/products.py", """
            from fastapi import APIRouter

            router = APIRouter()

            @router.get("/products")
            def get_products():
                return []

            @router.post("/products")
            def create_product(name: str, price: float):
                return {"name": name, "price": price}
            """);

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should extract router endpoints
        assertThat(result.success()).isTrue();
        assertThat(result.apiEndpoints()).hasSize(2);

        assertThat(result.apiEndpoints())
            .extracting(ApiEndpoint::method)
            .containsExactlyInAnyOrder("GET", "POST");
    }

    @Test
    void scan_withQueryParameter_extractsParameter() throws IOException {
        // Given: FastAPI endpoint with Query parameter
        createFile("app/search.py", """
            from fastapi import FastAPI, Query

            app = FastAPI()

            @app.get("/search")
            def search(query: str = Query(...), page: int = Query(1)):
                return {"query": query, "page": page}
            """);

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should extract Query parameters
        assertThat(result.success()).isTrue();
        assertThat(result.apiEndpoints()).hasSize(1);

        ApiEndpoint endpoint = result.apiEndpoints().get(0);
        assertThat(endpoint.requestSchema()).contains("query", "page");
    }

    @Test
    void scan_withBodyParameter_extractsParameter() throws IOException {
        // Given: FastAPI endpoint with request body
        createFile("app/create.py", """
            from fastapi import FastAPI
            from pydantic import BaseModel

            app = FastAPI()

            class UserCreate(BaseModel):
                name: str
                email: str

            @app.post("/users")
            def create_user(user: UserCreate):
                return user
            """);

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should extract body parameter
        assertThat(result.success()).isTrue();
        assertThat(result.apiEndpoints()).hasSize(1);

        ApiEndpoint endpoint = result.apiEndpoints().get(0);
        assertThat(endpoint.requestSchema()).contains("user");
        assertThat(endpoint.requestSchema()).contains("UserCreate");
    }

    @Test
    void scan_withNoFastAPICode_returnsEmpty() throws IOException {
        // Given: Python file without FastAPI code
        createFile("app/utils.py", """
            def helper_function():
                return "not a FastAPI endpoint"
            """);

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should return empty result
        assertThat(result.success()).isTrue();
        assertThat(result.apiEndpoints()).isEmpty();
    }

    @Test
    void scan_withNoPythonFiles_returnsEmptyResult() throws IOException {
        // Given: No Python files in project
        createDirectory("src/main/java");

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should return empty result
        assertThat(result.success()).isTrue();
        assertThat(result.apiEndpoints()).isEmpty();
    }

    @Test
    void appliesTo_withPythonFiles_returnsTrue() throws IOException {
        // Given: Project with Python files and FastAPI dependency
        createFile("app/test.py", "print('hello')");

        // Create mock dependency scan result with FastAPI
        ScanResult depResult = new ScanResult(
            "pip-dependencies",
            true,
            List.of(),  // components
            List.of(new com.docarchitect.core.model.Dependency("test-component", "fastapi", "fastapi", "0.100.0", "runtime", true)),  // dependencies
            List.of(),  // apiEndpoints
            List.of(),  // messageFlows
            List.of(),  // dataEntities
            List.of(),  // relationships
            List.of(),  // warnings
            List.of(),  // errors
            com.docarchitect.core.scanner.ScanStatistics.empty()  // statistics
        );

        Map<String, ScanResult> previousResults = Map.of("pip-dependencies", depResult);
        ScanContext contextWithDeps = new ScanContext(tempDir, List.of(tempDir), Map.of(), Map.of(), previousResults);

        // When: appliesTo is checked
        boolean applies = scanner.appliesTo(contextWithDeps);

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
    void scan_withMultiLineDecorator_extractsEndpoint() throws IOException {
        // Given: FastAPI endpoint with multi-line decorator
        createFile("app/routes/login.py", """
            from fastapi import APIRouter, Depends
            from fastapi.responses import HTMLResponse

            router = APIRouter(tags=["login"])

            @router.post(
                "/password-recovery-html-content/{email}",
                dependencies=[Depends(get_current_active_superuser)],
                response_class=HTMLResponse,
            )
            def recover_password_html_content(email: str, session: SessionDep):
                return HTMLResponse(content="test")
            """);

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should extract endpoint from multi-line decorator
        assertThat(result.success()).isTrue();
        assertThat(result.apiEndpoints()).hasSize(1);

        ApiEndpoint endpoint = result.apiEndpoints().get(0);
        assertThat(endpoint.type()).isEqualTo(ApiType.REST);
        assertThat(endpoint.path()).isEqualTo("/password-recovery-html-content/{email}");
        assertThat(endpoint.method()).isEqualTo("POST");
        assertThat(endpoint.requestSchema()).contains("email");
    }

    @Test
    void scan_withMultipleMultiLineDecorators_extractsAll() throws IOException {
        // Given: Multiple endpoints with multi-line decorators
        createFile("app/api/routes.py", """
            from fastapi import APIRouter

            router = APIRouter()

            @router.get(
                "/items",
                response_model=list,
            )
            def get_items():
                return []

            @router.post(
                "/items",
                status_code=201,
            )
            def create_item(item: dict):
                return item

            @router.put(
                "/items/{item_id}",
                response_model=dict,
            )
            def update_item(item_id: int, item: dict):
                return item
            """);

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should extract all 3 endpoints
        assertThat(result.success()).isTrue();
        assertThat(result.apiEndpoints()).hasSize(3);

        assertThat(result.apiEndpoints())
            .extracting(ApiEndpoint::method)
            .containsExactlyInAnyOrder("GET", "POST", "PUT");
    }

    @Test
    void scan_withKeywordOnlyParameters_extractsEndpoint() throws IOException {
        // Given: FastAPI endpoint with *args keyword-only parameter separator
        createFile("app/items.py", """
            from fastapi import APIRouter
            from typing import Any
            import uuid

            router = APIRouter()

            @router.put("/{id}", response_model=dict)
            def update_item(
                *,
                session: str,
                current_user: str,
                id: uuid.UUID,
                item_in: dict,
            ) -> Any:
                return {"id": id}
            """);

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should extract PUT endpoint
        assertThat(result.success()).isTrue();
        assertThat(result.apiEndpoints()).hasSize(1);

        ApiEndpoint endpoint = result.apiEndpoints().get(0);
        assertThat(endpoint.method()).isEqualTo("PUT");
        assertThat(endpoint.path()).isEqualTo("/{id}");
        assertThat(endpoint.requestSchema()).contains("id");
    }

    @Test
    void scan_withMultipleFunctionsCloselySpaced_extractsCorrectEndpoints() throws IOException {
        // Given: Multiple short FastAPI endpoints with functions close together
        // This tests that increasing MAX_FUNCTION_SEARCH_LINES doesn't cause
        // a decorator to match the wrong function
        createFile("app/api.py", """
            from fastapi import APIRouter

            router = APIRouter()

            @router.get("/users")
            def get_users():
                return []

            @router.post("/users")
            def create_user(name: str):
                return {"name": name}

            @router.delete("/users/{id}")
            def delete_user(id: int):
                return {"deleted": id}
            """);

        // When: Scanner is executed
        ScanResult result = scanner.scan(context);

        // Then: Should extract all 3 endpoints with correct paths/methods
        assertThat(result.success()).isTrue();
        assertThat(result.apiEndpoints()).hasSize(3);

        // Verify each endpoint matches its correct function
        assertThat(result.apiEndpoints())
            .extracting(ApiEndpoint::method, ApiEndpoint::path, ApiEndpoint::description)
            .containsExactlyInAnyOrder(
                tuple("GET", "/users", "api.get_users"),
                tuple("POST", "/users", "api.create_user"),
                tuple("DELETE", "/users/{id}", "api.delete_user")
            );
    }

    @Test
    void scan_readsTypesPrefixAndSkipsDependencies() throws IOException {
        createFile("app/deps.py", """
            SessionDep = Annotated[Session, Depends(get_db)]
            CurrentUser = Annotated[User, Depends(get_current_user)]
            """);
        createFile("app/items.py", """
            router = APIRouter(tags=["items"], prefix="/items")

            @router.put("/{id}", response_model=ItemPublic)
            def update_item(
                *,
                session: SessionDep,
                current_user: CurrentUser,
                id: uuid.UUID,
                item_in: ItemUpdate,  # the change
                tags: dict[str, list[Tag]],
                request: Request,
                limit: int = 100,
            ) -> Any:
                pass

            @router.get("/")
            async def read_items() -> list[ItemPublic]:
                pass

            @router.delete("/{id}")
            def delete_item(id: int) -> Any:
                pass
            """);

        assertThat(scanner.scan(context).apiEndpoints())
            .extracting(ApiEndpoint::path, ApiEndpoint::requestSchema, ApiEndpoint::responseSchema)
            .containsExactly(
                tuple("/items/{id}", "Path: id: uuid.UUID; Body: item_in: ItemUpdate, tags: dict[str, list[Tag]]", "ItemPublic"),
                tuple("/items/", null, "list[ItemPublic]"),
                tuple("/items/{id}", "Path: id: int", null));
    }

    @Test
    void scan_withRoutersInOtherFiles_addsAllPrefixes() throws IOException {
        createFile("src/shop/orders/views.py", """
            from fastapi import APIRouter
            router = APIRouter()

            @router.get("")
            def list_orders(): ...

            @router.get("/{order_id}", summary="One 'order'")
            def get_order(order_id: int): ...
            """);
        createFile("src/shop/orders/__init__.py", "from .views import router as order_router\n");
        createFile("src/shop/config.py", "ADMIN = '/admin'\n");
        createFile("src/shop/users.py", """
            import fastapi
            router = fastapi.APIRouter(
                prefix="/users",  # all users
            )

            @router.delete(path='/{id}')
            async def remove(id: int): ...
            """);
        createFile("src/shop/api.py", """
            from fastapi import APIRouter
            from shop import users, config
            from shop.orders import order_router

            api = APIRouter(prefix="/v1")
            api.include_router(order_router, prefix="/orders")
            api.include_router(users.router, prefix=config.ADMIN)
            api.include_router(users.router)
            """);
        createFile("src/shop/main.py", """
            from fastapi import FastAPI
            from .api import api as routes

            app = FastAPI()
            inner = FastAPI()
            inner.include_router(routes)
            app.mount("/api", app=inner)

            @app.get("/")
            def home(): ...
            """);

        assertThat(scanner.scan(context).apiEndpoints()).extracting(e -> e.method() + " " + e.path()).containsExactlyInAnyOrder(
            "GET /api/v1/orders", "GET /api/v1/orders/{order_id}", "DELETE /api/v1/admin/users/{id}", "DELETE /api/v1/users/{id}", "GET /");
    }

    @Test
    void scan_withRoutersThatIncludeEachOther_stops() throws IOException {
        createFile("app.py", """
            from fastapi import APIRouter
            a = APIRouter(prefix="/a")
            b = APIRouter(prefix="/b")
            a.include_router(b)
            b.include_router(a)

            @a.get("/x")
            def x(): ...
            """);

        assertThat(scanner.scan(context).apiEndpoints()).extracting(ApiEndpoint::path).containsExactly("/a/b/a/x");
    }
}
