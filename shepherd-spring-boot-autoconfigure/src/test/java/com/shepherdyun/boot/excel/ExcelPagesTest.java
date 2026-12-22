package com.shepherdyun.boot.excel;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntFunction;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class ExcelPagesTest {

    @Test
    void each_page_is_fetched_after_the_last_row_of_the_previous_one() {
        List<Integer> cursors = new ArrayList<>();
        IntFunction<List<Integer>> pages = ExcelPages.byCursor(last -> {
            cursors.add(last);
            int from = last == null ? 1 : last + 1;
            return IntStream.rangeClosed(from, Math.min(5, from + 1)).boxed().toList();
        });

        List<Integer> rows = new ArrayList<>();
        for (int pageNo = 1; ; pageNo++) {
            List<Integer> page = pages.apply(pageNo);
            if (page.isEmpty()) {
                break;
            }
            rows.addAll(page);
        }

        assertThat(rows).containsExactly(1, 2, 3, 4, 5);
        assertThat(cursors).containsExactly(null, 2, 4, 5);
    }
}
