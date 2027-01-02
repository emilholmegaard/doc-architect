package com.docarchitect.core.scanner.impl.java;

import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.ScannerTestBase;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests for {@link MicronautApiScanner} and {@link KotlinSpringApiScanner}.
 */
class JvmApiScannersTest extends ScannerTestBase {

    private static List<String> routes(ScanResult result) {
        return result.apiEndpoints().stream()
            .map(endpoint -> endpoint.method() + " " + endpoint.path() + " " + endpoint.description()).sorted().toList();
    }

    @Test
    void micronaut_withEndpointsInInterface_findsThemOnTheController() throws IOException {
        createFile("api/PolicyOperations.java", """
            package shop.api;
            import io.micronaut.http.annotation.Get;
            import io.micronaut.http.annotation.Post;
            public interface PolicyOperations {
                @Get("/{number}")
                Details get(@NotNull String number);
                @Post
                Result create(@Body @NotNull CreateCommand cmd);
            }
            """);
        createFile("web/PolicyController.java", """
            package shop.web;
            import io.micronaut.http.annotation.Controller;
            @Validated
            @Controller("/policies")
            public class PolicyController implements PolicyOperations {
                @Override
                public Details get(String number) { return null; }
            }
            """);
        createFile("web/PolicyClient.java", """
            package shop.web;
            import io.micronaut.http.annotation.Get;
            @Client("policies")
            public interface PolicyClient extends PolicyOperations { }
            """);

        MicronautApiScanner scanner = new MicronautApiScanner();

        assertThat(scanner.appliesTo(context)).isTrue();
        assertThat(routes(scanner.scan(context))).containsExactly(
            "GET /policies/{number} shop.web.PolicyController.get", "POST /policies shop.web.PolicyController.create");
    }

    @Test
    void micronaut_withKotlin_findsEndpoints() throws IOException {
        createFile("PaymentController.kt", """
            package shop.payment
            import io.micronaut.http.annotation.*

            @Controller("/payments")
            open class PaymentController(@Inject private val service: PaymentService) {
                @Get(uris = ["/", "/all"])
                suspend fun list(): List<Payment> = service.all()

                @Delete(value = "/{id}")
                open fun delete(@PathVariable id: String) { }
            }
            """);

        assertThat(routes(new MicronautApiScanner().scan(context))).containsExactly(
            "DELETE /payments/{id} shop.payment.PaymentController.delete",
            "GET /payments shop.payment.PaymentController.list",
            "GET /payments/all shop.payment.PaymentController.list");
    }

    @Test
    void kotlinSpring_withControllers_findsEndpoints() throws IOException {
        createFile("OrderController.kt", """
            package shop.orders
            import org.springframework.web.bind.annotation.*

            data class Order(val id: Long)

            @RestController
            @RequestMapping("/orders")
            class OrderController(private val orders: Orders) {
                @GetMapping
                fun all() = orders.all()

                // @GetMapping("/old")
                @PreAuthorize("hasRole('ADMIN')")
                @PostMapping(path = ["/import"], consumes = ["text/csv"])
                fun import(@RequestBody body: String): Order { return orders.import(body) }

                @RequestMapping(value = ["/{id}"], method = [RequestMethod.PUT, RequestMethod.PATCH])
                fun change(@PathVariable id: Long) = Unit
            }

            class Helper {
                @GetMapping("/not-a-controller")
                fun no() = 1
            }
            """);
        KotlinSpringApiScanner scanner = new KotlinSpringApiScanner();

        assertThat(scanner.appliesTo(context)).isTrue();
        assertThat(routes(scanner.scan(context))).containsExactly(
            "GET /orders shop.orders.OrderController.all",
            "PATCH /orders/{id} shop.orders.OrderController.change",
            "POST /orders/import shop.orders.OrderController.import",
            "PUT /orders/{id} shop.orders.OrderController.change");
    }

    @Test
    void appliesTo_withoutFramework_isFalse() throws IOException {
        createFile("Main.kt", "fun main() = println(1)");

        assertThat(new MicronautApiScanner().appliesTo(context)).isFalse();
        assertThat(new KotlinSpringApiScanner().appliesTo(context)).isFalse();
    }

    @Test
    void kotlinSpring_withComposedAnnotationAndConstants_resolvesThem() throws IOException {
        createFile("InternalController.kt", """
            package shop
            import org.springframework.web.bind.annotation.*

            @RestController
            @RequestMapping
            annotation class InternalController(
                @get:AliasFor(annotation = RequestMapping::class, attribute = "value") val value: Array<String> = []
            )
            """);
        createFile("Paths.kt", """
            package shop
            object Paths {
                const val BASE = "/internal"
                const val ORDERS = BASE + "/orders"
            }
            object Other { const val BASE = "/other" }
            """);
        createFile("DataController.kt", """
            package shop
            @InternalController(["/data"])
            class DataController : AbstractDataController()
            """);
        createFile("AbstractDataController.kt", """
            package shop
            import org.springframework.web.bind.annotation.GetMapping
            abstract class AbstractDataController {
                @GetMapping("/generate") fun generate() {}
            }
            """);
        createFile("OrderController.kt", """
            package shop
            import org.springframework.web.bind.annotation.*
            @RestController
            @RequestMapping("${Paths.ORDERS}/v1", Paths.ORDERS)
            class OrderController {
                @RequestMapping(Other.BASE, method = [RequestMethod.POST]) fun other() {}
            }
            """);

        assertThat(routes(new KotlinSpringApiScanner().scan(context))).containsExactly(
            "GET /data/generate shop.DataController.generate",
            "POST /internal/orders/other shop.OrderController.other",
            "POST /internal/orders/v1/other shop.OrderController.other");
    }
}
