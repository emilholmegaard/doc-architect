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
}
