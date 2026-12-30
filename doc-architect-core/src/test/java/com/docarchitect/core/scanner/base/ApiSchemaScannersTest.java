package com.docarchitect.core.scanner.base;

import com.docarchitect.core.model.ApiEndpoint;
import com.docarchitect.core.model.ApiSchema;
import com.docarchitect.core.model.ApiType;
import com.docarchitect.core.model.Component;
import com.docarchitect.core.model.ComponentType;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.ScanStatistics;
import com.docarchitect.core.scanner.Scanner;
import com.docarchitect.core.scanner.ScannerTestBase;
import com.docarchitect.core.scanner.impl.dotnet.DotNetApiSchemaScanner;
import com.docarchitect.core.scanner.impl.java.JavaApiSchemaScanner;
import com.docarchitect.core.scanner.impl.python.PythonApiSchemaScanner;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ApiSchemaScannersTest extends ScannerTestBase {

    private static ApiEndpoint endpoint(String componentId, String request, String response) {
        return new ApiEndpoint(componentId, ApiType.REST, "/x", "POST", null, request, response, null);
    }

    private ScanContext after(List<Component> components, ApiEndpoint... endpoints) {
        ScanResult previous = new ScanResult("api", true, components, List.of(), List.of(endpoints), List.of(), List.of(),
            List.of(), List.of(), List.of(), ScanStatistics.empty());
        return new ScanContext(tempDir, List.of(tempDir), Map.of(), Map.of(), Map.of("api", previous));
    }

    private List<String> scan(Scanner scanner, List<Component> components, ApiEndpoint... endpoints) {
        ScanContext scanContext = after(components, endpoints);
        assertThat(scanner.appliesTo(scanContext)).isTrue();
        return scanner.scan(scanContext).apiSchemas().stream().map(ApiSchemaScannersTest::describe).toList();
    }

    /** Writes a schema as {@code Name{field:type?}}, where the question mark means that the field is optional. */
    private static String describe(ApiSchema schema) {
        return schema.name() + (schema.values().isEmpty()
            ? schema.fields().stream().map(field -> field.name() + ":" + field.dataType() + (field.nullable() ? "?" : "")).toList()
            : schema.values());
    }

    @Test
    void java_followsFieldsAndSuperclasses() throws IOException {
        createFile("shop/OrderController.java", "package shop; class OrderController {}");
        createFile("shop/Dtos.java", """
            package shop;
            class Base { private Long id; private static final int X = 1; }
            class Order extends Base {
                @NotNull private List<@Valid Line> lines;
                @JsonProperty("order_status") private Status status;
                @JsonIgnore private String secret;
                private transient int cache;
            }
            record Line(int amount, @JsonProperty(value = "sku") String product) {}
            enum Status { OPEN, @JsonProperty("done") CLOSED }
            class Unused { String a; }
            """);

        assertThat(scan(new JavaApiSchemaScanner(), List.of(),
            endpoint("OrderController", "PathVariable:id:Long, RequestBody:order:Order", "ResponseEntity<Order>")))
            .containsExactly("Line[amount:int, sku:String?]",
                "Order[id:Long?, lines:List<Line>, order_status:Status?]", "Status[OPEN, done]");
    }

    @Test
    void java_withSameNameInTwoServices_usesTheOneInTheSameService() throws IOException {
        for (String service : List.of("users", "billing")) {
            createFile(service + "/src/" + service + "/Api.java", "package " + service + "; class Api {}");
            createFile(service + "/src/" + service + "/Account.java",
                "package " + service + "; class Account { String " + service + "; }");
        }
        Component api = new Component("id1", "Api", ComponentType.SERVICE, null, null, null,
            Map.of("fullyQualifiedName", "billing.Api"));

        assertThat(scan(new JavaApiSchemaScanner(), List.of(api), endpoint("id1", null, "Account")))
            .containsExactly("Account[billing:String?]");
    }

    @Test
    void python_readsModelsWithDefaultsAndInheritance() throws IOException {
        createFile("app/items.py", "router = APIRouter()");
        createFile("app/models.py", """
            class ItemBase(SQLModel):
                \"""Shared: fields\"""
                title: str = Field(min_length=1, max_length=255)
                description: str | None = Field(default=None)  # shown: in lists


            class Item(ItemBase, table=True):
                id: uuid.UUID = Field(
                    default_factory=uuid.uuid4,
                    primary_key=True,
                )
                kind: Kind = Kind.big
                tags: list["Tag"]
                price_cents: int = Field(..., alias="priceCents")
                owner: User | None = Relationship(back_populates="items")
                model_config = ConfigDict(extra="forbid")
                CACHE: ClassVar[int] = 1

                def total(self) -> int:
                    count: int = 1
                    return count

            class Tag(BaseModel):
                name: str

            class Kind(str, Enum):
                big = "BIG"
                small = "SMALL"
            """);

        assertThat(scan(new PythonApiSchemaScanner(), List.of(), endpoint("items", "Path: id: int; Body: item: Item", "Message")))
            .containsExactly(
                "Item[title:str, description:str | None?, id:uuid.UUID?, kind:Kind?, tags:list[\"Tag\"], priceCents:int]",
                "Kind[BIG, SMALL]", "Tag[name:str]");
    }

    @Test
    void dotnet_readsPropertiesRecordsAndEnums() throws IOException {
        createFile("Web/BasketController.cs", "public class BasketController : Controller { }");
        createFile("Web/Models.cs", """
            namespace Web;
            public class Basket : BaseModel<int>
            {
                // public string Hidden { get; set; }
                public required List<Line> Lines { get; init; } = new();
                public string? Note { get; set; }
                [JsonPropertyName("buyer_id")]
                public string BuyerId { get; set; }
                [JsonIgnore] public string Secret { get; set; }
                public int Total => Lines.Count;
                private int Internal { get; set; }
                public State State { get; set; }
                public class Nested { public int InNested { get; set; } }
            }
            public class BaseModel<T> { public int ID { get; set; } }
            public record Line(string Sku, [Range(1, 9)] int Amount, decimal? Price = null);
            public enum State { Open = 1, [Obsolete] Closed }
            """);

        assertThat(scan(new DotNetApiSchemaScanner(), List.of(),
            endpoint("BasketController", "Body: basket: Basket", "Task<IActionResult>")))
            .containsExactly(
                "Basket[id:int, lines:List<Line>, note:string?, buyer_id:string, total:int, state:State]",
                "Line[sku:string, amount:int, price:decimal?]", "State[Open, Closed]");
    }

    @Test
    void scan_withoutEndpointsInTheLanguage_findsNothing() throws IOException {
        createFile("a/Order.java", "class Order { int id; }");

        assertThat(scan(new JavaApiSchemaScanner(), List.of(), endpoint("orders", null, "Order"))).isEmpty();
        assertThat(Arrays.asList(new JavaApiSchemaScanner(), new PythonApiSchemaScanner(), new DotNetApiSchemaScanner()))
            .noneMatch(scanner -> scanner.appliesTo(context));
    }
}
