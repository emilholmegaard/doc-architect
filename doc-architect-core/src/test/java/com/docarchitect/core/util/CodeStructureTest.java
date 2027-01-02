package com.docarchitect.core.util;

import com.docarchitect.core.model.CodeType;
import com.docarchitect.core.model.CodeType.Member;
import com.docarchitect.core.model.Component;
import com.docarchitect.core.model.ComponentType;
import com.docarchitect.core.scanner.ScanContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CodeStructureTest {

    private static CodeType type(String path, String source, String name) {
        return CodeStructure.read(path, source).stream().filter(type -> type.name().equals(name)).findFirst().orElseThrow();
    }

    private static List<String> names(List<Member> members) {
        return members.stream().map(member -> member.name() + (member.type() == null ? "" : ": " + member.type())).toList();
    }

    @Test
    void read_java_findsMembersParentsAndUses() {
        String source = """
            package shop;
            // class Ignored {}
            @Service
            public class OrderService extends BaseService<Order> implements Closeable {
                private static final String TEXT = "class Fake { int x; }";
                @Autowired(required = false)
                private OrderRepository repository;
                private final List<Item> items = new ArrayList<>();
                public OrderService(OrderRepository repository) { this.repository = repository; }
                @GetMapping("/orders/{id}")
                public Order find(@PathVariable("id") long id, String name) throws IOException {
                    int local = 1;
                    return repository.find(id);
                }
            }
            interface OrderRepository { Order find(long id); }
            record Order(long id, Status status) {}
            enum Status { OPEN, CLOSED }
            """;
        CodeType service = type("a/OrderService.java", source, "OrderService");

        assertThat(service.parents()).containsExactly("BaseService", "Closeable");
        assertThat(service.uses()).contains("OrderRepository", "Order");
        assertThat(names(service.fields())).containsExactly("TEXT: String", "repository: OrderRepository", "items: List<Item>");
        assertThat(names(service.methods())).containsExactly("find(id, name): Order");
        assertThat(service.line()).isEqualTo(4);
        assertThat(names(type("a/O.java", source, "Order").fields())).containsExactly("id: long", "status: Status");
        assertThat(names(type("a/O.java", source, "Status").fields())).containsExactly("OPEN", "CLOSED");
        assertThat(CodeStructure.read("a/O.java", source)).hasSize(4);
    }

    @Test
    void read_csharpAndKotlinAndTypeScriptAndPhp_findsFields() {
        CodeType basket = type("Basket.cs", """
            public class Basket : Entity, IBasket
            {
                [Key] public int Id { get; set; }
                public List<Item> Items { get; private set; } = new();
                public decimal Total(int tax) => 0;
            }
            """, "Basket");
        assertThat(basket.parents()).containsExactly("Entity", "IBasket");
        assertThat(names(basket.fields())).containsExactly("Id: int", "Items: List<Item>");
        assertThat(names(basket.methods())).containsExactly("Total(tax): decimal");

        CodeType owner = type("Owner.kt", """
            data class Owner(val id: Int, var name: String?) : Person(), Named {
                val pets: List<Pet> = listOf()
                fun add(pet: Pet): Boolean { return true }
            }
            class Empty
            class Next(val a: String)
            """, "Owner");
        assertThat(owner.parents()).containsExactly("Person", "Named");
        assertThat(names(owner.fields())).containsExactly("id: Int", "name: String?", "pets: List<Pet>");
        assertThat(names(owner.methods())).containsExactly("add(pet): Boolean");

        CodeType cart = type("cart.ts", """
            @Injectable()
            export class CartService extends Base {
              private total = 0
              items?: Item[]
              constructor(private readonly http: HttpClient, name: string) { super() }
              async add(item: Item): Promise<void> { this.items.push(item) }
            }
            interface Item { id: string; price: number }
            """, "CartService");
        assertThat(cart.parents()).containsExactly("Base");
        assertThat(cart.uses()).containsExactly("Item");
        assertThat(names(cart.fields())).containsExactly("total", "items: Item[]", "http: HttpClient");
        assertThat(names(cart.methods())).containsExactly("add(item): Promise<void>");

        CodeType user = type("User.php", """
            <?php
            class User extends Model implements Countable {
                protected ?string $name = 'class X {';
                public function __construct(private Mailer $mailer) {}
                public function orders(int $limit): HasMany { return $this->hasMany(Order::class); }
            }
            """, "User");
        assertThat(user.parents()).containsExactly("Model", "Countable");
        assertThat(names(user.fields())).containsExactly("name: ?string", "mailer: Mailer");
        assertThat(names(user.methods())).containsExactly("orders(limit): HasMany");
    }

    @Test
    void read_goPythonAndRuby_findsMembers() {
        CodeType store = type("store.go", """
            package shop
            type Store struct {
                Base
                db   *sql.DB
                Name string `json:"name"`
            }
            type Base struct { ID int }
            func (s *Store) Find(id int) (*Order, error) { return nil, nil }
            type Order struct {
                ID int
            }
            """, "Store");
        assertThat(store.parents()).containsExactly("Base");
        assertThat(store.uses()).containsExactly("Order");
        assertThat(names(store.fields())).containsExactly("db: *sql.DB", "Name: string");
        assertThat(names(store.methods())).containsExactly("Find()");

        CodeType order = type("order.py", """
            class Order(models.Model, metaclass=Meta):
                name: str = "x"
                total = models.DecimalField()
                def __init__(self, repo):
                    self.repo = Repo()
                async def pay(self, amount: int = 0) -> None:
                    Invoice()
            class Invoice:
                pass
            """, "Order");
        assertThat(order.parents()).containsExactly("Model");
        assertThat(order.uses()).containsExactly("Invoice");
        assertThat(names(order.fields())).containsExactly("name: str", "total: models.DecimalField", "repo: Repo");
        assertThat(names(order.methods())).containsExactly("pay(amount)");

        CodeType account = type("account.rb", """
            class Account < ApplicationRecord
              has_many :users, dependent: :destroy
              attr_reader :a, :b
              def close!
                User.all
              end
            end
            class User
            end
            """, "Account");
        assertThat(account.parents()).containsExactly("ApplicationRecord");
        assertThat(account.uses()).containsExactly("User");
        assertThat(names(account.fields())).containsExactly("users: has_many", "a", "b");
        assertThat(names(account.methods())).containsExactly("close!()");
    }

    @Test
    void read_project_connectsTypesInTheSameContainer(@TempDir Path directory) throws IOException {
        for (String service : List.of("orders", "users")) {
            Files.createDirectories(directory.resolve(service + "/src"));
            Files.writeString(directory.resolve(service + "/src/Item.java"), "class Item { int id; }");
            Files.writeString(directory.resolve(service + "/src/Use.java"), "class " + service.toUpperCase() + " { Item item; }".replace("ORDERS", "Orders"));
        }
        Files.createDirectories(directory.resolve("orders/examples"));
        Files.writeString(directory.resolve("orders/examples/Example.java"), "class Example {}");
        ScanContext context = new ScanContext(directory, List.of(directory), Map.of(), Map.of(), Map.of());

        List<CodeType> types = CodeStructure.read(context, List.of(
            new Component("o", "orders", ComponentType.SERVICE, null, null, "orders", Map.of()),
            new Component("u", "users", ComponentType.SERVICE, null, null, "users", Map.of())));

        assertThat(types).extracting(CodeType::id).contains("Item (orders/src/Item.java)", "Item (users/src/Item.java)").doesNotContain("Example");
        assertThat(types).filteredOn(type -> type.name().equals("ORDERS")).singleElement().satisfies(type -> {
            assertThat(type.containerId()).isEqualTo("o");
            assertThat(type.uses()).containsExactly("Item (orders/src/Item.java)");
        });
    }
}
