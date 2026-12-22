package com.shepherdyun.boot.excel;

import org.apache.fesod.sheet.context.AnalysisContext;
import org.apache.fesod.sheet.read.metadata.holder.ReadRowHolder;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class BatchReadListenerTest {

    /** 收尾阶段不读 context，传 null 即可。 */
    private static final AnalysisContext NO_CONTEXT = null;

    private static final java.util.function.LongConsumer NO_PROGRESS = processed -> { };

    @Test
    void flushes_when_batch_is_full_and_again_at_the_end() {
        List<List<String>> batches = new ArrayList<>();
        BatchReadListener<String> listener =
                new BatchReadListener<>(batch -> batches.add(List.copyOf(batch)), null, 2, 100, NO_PROGRESS);

        listener.invoke("a", row(2));
        listener.invoke("b", row(3));
        assertThat(batches).as("满 2 条即冲刷").hasSize(1);

        listener.invoke("c", row(4));
        listener.doAfterAllAnalysed(NO_CONTEXT);

        assertThat(batches).containsExactly(List.of("a", "b"), List.of("c"));
        assertThat(listener.total()).isEqualTo(3);
        assertThat(listener.succeeded()).isEqualTo(3);
        assertThat(listener.errors()).isEmpty();
    }

    @Test
    void consumer_failure_marks_the_whole_batch_failed_but_parsing_continues() {
        List<List<String>> ok = new ArrayList<>();
        BatchReadListener<String> listener = new BatchReadListener<>(batch -> {
            if (batch.contains("bad")) {
                throw new IllegalStateException("写库唯一键冲突");
            }
            ok.add(List.copyOf(batch));
        }, null, 2, 100, NO_PROGRESS);

        listener.invoke("bad", row(2));
        listener.invoke("x", row(3));   // 第 1 批炸
        listener.invoke("y", row(4));
        listener.invoke("z", row(5));   // 第 2 批成功
        listener.doAfterAllAnalysed(NO_CONTEXT);

        assertThat(ok).as("解析未中断，后续批次照常入库").containsExactly(List.of("y", "z"));
        assertThat(listener.total()).isEqualTo(4);
        assertThat(listener.succeeded()).isEqualTo(2);
        assertThat(listener.errors()).hasSize(2);
        assertThat(listener.errors()).allSatisfy(e ->
                assertThat(e.message()).contains("写库唯一键冲突"));
        // 第 1 批是第 1、2 条数据 → Excel 行号 2、3
        assertThat(listener.errors()).extracting(ExcelRowError::rowNum).containsExactly(2, 3);
    }

    @Test
    void exceeding_max_rows_aborts_with_too_many_rows() {
        BatchReadListener<String> listener =
                new BatchReadListener<>(batch -> { }, null, 100, 2, NO_PROGRESS);

        listener.invoke("a", row(2));
        listener.invoke("b", row(3));

        assertThatThrownBy(() -> listener.invoke("c", row(4)))
                .isInstanceOf(ExcelException.class)
                .hasFieldOrPropertyWithValue("errorCode", ExcelErrorCode.TOO_MANY_ROWS)
                .hasMessageContaining("2");
    }

    @Test
    void empty_input_flushes_nothing() {
        List<List<String>> batches = new ArrayList<>();
        BatchReadListener<String> listener =
                new BatchReadListener<>(batch -> batches.add(List.copyOf(batch)), null, 2, 100, NO_PROGRESS);

        listener.doAfterAllAnalysed(NO_CONTEXT);

        assertThat(batches).isEmpty();
        assertThat(listener.total()).isZero();
    }

    @Test
    void progress_counts_rows_read_even_when_the_batch_size_is_zero() {
        List<Long> progress = new ArrayList<>();
        BatchReadListener<String> listener =
                new BatchReadListener<>(batch -> { }, null, 0, 100, progress::add);

        listener.invoke("a", row(2));
        listener.invoke("b", row(3));

        assertThat(progress).containsExactly(1L, 2L);
    }

    /** @param rowNum 用户在 Excel 里看到的行号，从 1 开始 */
    private static AnalysisContext row(int rowNum) {
        ReadRowHolder holder = mock(ReadRowHolder.class);
        when(holder.getRowIndex()).thenReturn(rowNum - 1);
        AnalysisContext context = mock(AnalysisContext.class);
        when(context.readRowHolder()).thenReturn(holder);
        return context;
    }
}
