package com.docarchitect.core.util;

import com.docarchitect.core.model.ApiSchema;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class TypeExpressionTest {

    private static String text(TypeExpression type) {
        return type.name() + (type.arguments().isEmpty() ? ""
            : type.arguments().stream().map(TypeExpressionTest::text).collect(Collectors.joining(";", "(", ")")))
            + (type.nullable() ? "?" : "");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '#', value = {
        "com.shop.Order # Order",
        "ResponseEntity<List<Order>> # List(Order)",
        "Task<ActionResult<Order>> # Order",
        "Map<String, List<Order>> # Map(String;List(Order))",
        "Order[] # List(Order)",
        "Optional<Order> # Order?",
        "int? # int?",
        "list[Order] | None # list(Order)?",
        "Optional['Order'] # Order?",
        "Union[A, B, None] # Union(A;B)?",
        "A | B # Union(A;B)",
        "Annotated[str, Query(max_length=3)] # str",
        "ResponseEntity<?> # ?",
        "List<? extends Order> # List(Order)",
        "@Valid Order # Order",
        "None # None"
    })
    void parse_readsTypesOfEachLanguage(String source, String expected) {
        assertThat(text(TypeExpression.parse(source))).isEqualTo(expected);
    }

    @Test
    void split_ignoresSeparatorsInBracketsAndQuotes() {
        assertThat(TypeExpression.split("a: Map<K, V>, b = f(1, 2), c = ',', ", ','))
            .containsExactly("a: Map<K, V>", "b = f(1, 2)", "c = ','");
    }

    @Test
    void lookup_withSameNames_usesTheClosestAndNothingIfAmbiguous() {
        ApiSchema first = new ApiSchema("User", "a/src/User.java", List.of(), List.of());
        ApiSchema second = new ApiSchema("User", "b/src/User.java", List.of(), List.of());
        ApiSchemaLookup lookup = new ApiSchemaLookup(List.of(first, second));

        assertThat(lookup.find("User", "b/src/Api.java")).contains(second);
        assertThat(lookup.find("User", "c/Api.java")).isEmpty();
        assertThat(lookup.find("User", null)).isEmpty();
        assertThat(new ApiSchemaLookup(List.of(first)).find("User", null)).contains(first);
    }
}
