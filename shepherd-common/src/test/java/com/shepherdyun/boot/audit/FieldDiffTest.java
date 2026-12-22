package com.shepherdyun.boot.audit;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class FieldDiffTest {

    static class Order {
        Integer status;
        BigDecimal amount;
        String phone;
        String secret;
        List<String> tags = new ArrayList<>();

        Order(Integer status, String amount, String phone, String secret) {
            this.status = status;
            this.amount = amount == null ? null : new BigDecimal(amount);
            this.phone = phone;
            this.secret = secret;
        }
    }

    private static final FieldDiff<Order> DIFF = FieldDiff.<Order>builder()
            .field("status", "状态", o -> o.status)
            .field("amount", "金额", o -> o.amount)
            .masked("phone", "手机号", o -> o.phone)
            .build();

    /** 白名单：没列出的字段即使变了也不能进日志，密码之类才不会误记。 */
    @Test
    void only_listed_fields_are_reported() {
        var before = DIFF.snapshot(new Order(1, "10", "138", "old"));

        assertThat(before.compareTo(new Order(2, "10", "138", "new")))
                .containsExactly(new FieldChange("status", "状态", "1", "2"));
    }

    /** 查出对象后原地修改是 MyBatis-Plus 的常见写法，快照必须在修改前就取好值。 */
    @Test
    void mutating_the_same_instance_after_snapshot_is_detected() {
        Order order = new Order(1, "10", "138", null);
        var before = DIFF.snapshot(order);
        order.status = 2;

        assertThat(before.compareTo(order))
                .containsExactly(new FieldChange("status", "状态", "1", "2"));
    }

    /** 字段值本身是可变集合时，快照里拿到的是同一个引用，只比 equals 会漏掉原地增删。 */
    @Test
    void mutating_a_collection_value_in_place_is_detected() {
        FieldDiff<Order> diff = FieldDiff.<Order>builder().field("tags", "标签", o -> o.tags).build();
        Order order = new Order(1, null, null, null);
        order.tags.add("a");
        var before = diff.snapshot(order);
        order.tags.add("b");

        assertThat(before.compareTo(order))
                .containsExactly(new FieldChange("tags", "标签", "[a]", "[a, b]"));
    }

    @Test
    void formatter_turns_values_into_readable_text() {
        FieldDiff<Order> diff = FieldDiff.<Order>builder()
                .field("status", "状态", o -> o.status, s -> s == 1 ? "待审核" : "已通过")
                .build();

        assertThat(diff.snapshot(new Order(1, null, null, null)).compareTo(new Order(2, null, null, null)))
                .containsExactly(new FieldChange("status", "状态", "待审核", "已通过"));
        // null 不进 formatter，否则上面的 lambda 会 NPE
        assertThat(diff.snapshot(new Order(null, null, null, null)).compareTo(new Order(2, null, null, null)))
                .containsExactly(new FieldChange("status", "状态", null, "已通过"));
        // 判等用原始值：2 与 3 文案相同，但确实改了
        assertThat(diff.snapshot(new Order(2, null, null, null)).compareTo(new Order(3, null, null, null)))
                .containsExactly(new FieldChange("status", "状态", "已通过", "已通过"));
    }

    @Test
    void masked_field_reports_the_change_without_values() {
        assertThat(DIFF.snapshot(new Order(1, null, "138", null)).compareTo(new Order(1, null, "139", null)))
                .containsExactly(new FieldChange("phone", "手机号", "***", "***"));
        assertThat(DIFF.snapshot(new Order(1, null, null, null)).compareTo(new Order(1, null, "139", null)))
                .containsExactly(new FieldChange("phone", "手机号", null, "***"));
    }

    /** 数据库 DECIMAL(10,2) 读回来是 1.00，前端传的是 1.0，业务上没改。 */
    @Test
    void big_decimal_scale_difference_is_not_a_change() {
        assertThat(DIFF.snapshot(new Order(1, "1.0", null, null)).compareTo(new Order(1, "1.00", null, null)))
                .isEmpty();
    }

    @Test
    void null_before_means_created_and_null_after_means_deleted() {
        Order order = new Order(1, null, null, null);

        assertThat(DIFF.snapshot(null).compareTo(order))
                .containsExactly(new FieldChange("status", "状态", null, "1"));
        assertThat(DIFF.snapshot(order).compareTo(null))
                .containsExactly(new FieldChange("status", "状态", "1", null));
        assertThat(DIFF.snapshot(null).compareTo(null)).isEmpty();
    }

    @Test
    void empty_or_duplicate_fields_are_rejected() {
        assertThatIllegalArgumentException().isThrownBy(() -> FieldDiff.<Order>builder().build());
        assertThatIllegalArgumentException()
                .isThrownBy(() -> FieldDiff.<Order>builder()
                        .field("status", "状态", o -> o.status)
                        .masked("status", "状态2", o -> o.status)
                        .build())
                .withMessageContaining("status");
    }

    /** 「原地改 → updateById → 重新 selectById」是常见写法：更新会清空一级缓存，拿到的是内容相同的新实例。 */
    @Test
    void collection_mutated_in_place_then_reloaded_is_detected() {
        FieldDiff<Order> diff = FieldDiff.<Order>builder().field("tags", "标签", o -> o.tags).build();
        Order order = new Order(1, null, null, null);
        order.tags.add("a");
        var before = diff.snapshot(order);
        order.tags.add("b");
        Order reloaded = new Order(1, null, null, null);
        reloaded.tags.addAll(List.of("a", "b"));

        assertThat(before.compareTo(reloaded))
                .containsExactly(new FieldChange("tags", "标签", "[a]", "[a, b]"));
    }
}
