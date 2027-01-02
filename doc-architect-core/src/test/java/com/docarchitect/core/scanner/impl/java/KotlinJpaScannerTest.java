package com.docarchitect.core.scanner.impl.java;

import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.ScannerTestBase;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/**
 * Tests for {@link KotlinJpaScanner}.
 */
class KotlinJpaScannerTest extends ScannerTestBase {

    private final KotlinJpaScanner scanner = new KotlinJpaScanner();

    private static String fields(ScanResult result, String table) {
        DataEntity entity = result.dataEntities().stream().filter(found -> found.name().equals(table)).findFirst().orElseThrow();
        return entity.fields().stream().map(field -> field.name() + ":" + field.dataType() + (field.nullable() ? "?" : ""))
            .collect(Collectors.joining(", ", "[" + entity.primaryKey() + "] ", ""));
    }

    @Test
    void scan_withEntities_readsConstructorAndBody() throws IOException {
        createFile("Base.kt", """
            package shop
            import jakarta.persistence.*
            @MappedSuperclass
            abstract class Base {
                @Id @GeneratedValue var id: Long = 0
                @Transient var isNew = true
            }
            """);
        createFile("UserAccount.kt", """
            package shop
            import jakarta.persistence.*

            @Entity
            data class UserAccount(
                @Column(name = "mail") val email: String,
                val nickName: String? = null,
                @Embedded val address: Address = Address(),
            ) : Base() {
                @OneToMany(mappedBy = "owner")
                var orders: MutableList<Order> = mutableListOf()

                val display: String
                    get() { val text = nickName; return text ?: email }

                fun rename(name: String) { val old = nickName }
            }

            @Embeddable
            class Address(val city: String = "")
            """);

        ScanResult result = scanner.scan(context);

        assertThat(scanner.appliesTo(context)).isTrue();
        assertThat(result.dataEntities()).extracting(DataEntity::name).containsExactly("user_account");
        assertThat(result.dataEntities()).extracting(DataEntity::componentId).containsExactly("shop.UserAccount");
        assertThat(fields(result, "user_account")).isEqualTo("[id] id:Long, mail:String, nick_name:String?, city:String");
    }

    @Test
    void scan_withRelations_keepsTheSideWithTheKey() throws IOException {
        createFile("Model.kt", """
            package shop
            import javax.persistence.*

            @Entity class User(@Id val id: Long)

            @Entity
            @Table(name = "orders")
            class Order(
                @Id val id: Long,
                @ManyToOne(fetch = FetchType.LAZY) val owner: User,
                @OneToOne @JoinColumn(name = "payer") val paidBy: User?,
                @ManyToMany @JoinTable(name = "order_tag") val tags: MutableSet<Tag>,
                @OneToMany @JoinColumn(name = "order_ref") val notes: List<Note>,
                @ElementCollection val codes: Set<String>,
            )
            @Entity class Tag(@Id val id: Long, @ManyToMany(mappedBy = "tags") val orders: Set<Order>)
            @Entity class Note(@Id val id: Long)
            @Entity class SpecialNote(val special: String) : Note(1)
            """);

        ScanResult result = scanner.scan(context);

        assertThat(result.dataEntities()).extracting(DataEntity::name)
            .containsExactlyInAnyOrder("user", "orders", "order_tag", "orders_codes", "tag", "note");
        assertThat(fields(result, "orders")).isEqualTo("[id] id:Long, owner_id:Long, payer:Long?");
        assertThat(result.relationships()).extracting(Relationship::sourceId, Relationship::targetId).containsExactlyInAnyOrder(
            tuple("shop.Order", "shop.User"), tuple("shop.Order", "shop.User"),
            tuple("order_tag", "shop.Order"), tuple("order_tag", "shop.Tag"),
            tuple("shop.Note", "shop.Order"),
            tuple("orders_codes", "shop.Order"));
    }
}
