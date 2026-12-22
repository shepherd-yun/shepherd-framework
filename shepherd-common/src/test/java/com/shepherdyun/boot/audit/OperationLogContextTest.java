package com.shepherdyun.boot.audit;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

class OperationLogContextTest {

    private static final FieldChange A = new FieldChange("a", "A", "1", "2");
    private static final FieldChange B = new FieldChange("b", "B", "1", "2");
    private static final FieldChange C = new FieldChange("c", "C", "1", "2");

    /** 单测与定时任务会绕过切面直接调业务方法，此时不能报错，也不能把变更留给下一次。 */
    @Test
    void changes_outside_a_scope_are_ignored() {
        OperationLogContext.changes(List.of(A));

        try (var scope = OperationLogContext.open()) {
            assertThat(scope.changes()).isEmpty();
        }
    }

    @Test
    void changes_accumulate_within_a_scope() {
        try (var scope = OperationLogContext.open()) {
            OperationLogContext.changes(List.of(A));
            OperationLogContext.changes(List.of(B));

            assertThat(scope.changes()).containsExactly(A, B);
        }
    }

    @Test
    void nested_scopes_keep_their_own_changes() {
        try (var outer = OperationLogContext.open()) {
            OperationLogContext.changes(List.of(A));
            try (var inner = OperationLogContext.open()) {
                OperationLogContext.changes(List.of(B));
                assertThat(inner.changes()).containsExactly(B);
            }
            OperationLogContext.changes(List.of(C));

            assertThat(outer.changes()).containsExactly(A, C);
        }
    }

    @Test
    void closing_a_scope_leaves_nothing_behind() {
        var first = OperationLogContext.open();
        OperationLogContext.changes(List.of(A));
        first.close();
        OperationLogContext.changes(List.of(B));

        assertThat(first.changes()).containsExactly(A);
        try (var second = OperationLogContext.open()) {
            assertThat(second.changes()).isEmpty();
        }
    }

    /** 在提交处就报错，好过等到组装日志时才 NPE，那时会盖掉业务自己的异常。 */
    @Test
    void null_change_is_rejected_where_it_is_submitted() {
        try (var scope = OperationLogContext.open()) {
            assertThatNullPointerException()
                    .isThrownBy(() -> OperationLogContext.changes(java.util.Collections.singletonList(null)));
            assertThat(scope.changes()).isEmpty();
        }
    }
}
