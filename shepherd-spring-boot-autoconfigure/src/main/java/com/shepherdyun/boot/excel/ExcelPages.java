package com.shepherdyun.boot.excel;

import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.function.Function;
import java.util.function.IntFunction;

/** 导出取数的分页方式，同步的 {@link ExcelResponses#writeStream} 与异步导出通用。 */
public final class ExcelPages {

    private ExcelPages() {
    }

    /**
     * 按游标取数：每次拿上一页的最后一行去取下一页，首页拿到 {@code null}。
     *
     * <p>按页码取数会翻译成 {@code LIMIT offset, size}，数据库要先扫过 offset 行再丢掉，越往后越慢；
     * 导出期间有增删时还会漏行或重行。{@code WHERE id > ? ORDER BY id LIMIT ?} 没有这两个问题。
     *
     * <p>返回值记着读到哪一行，<b>每次导出都要新建一个</b>，不能存成常量共用。
     */
    public static <T> IntFunction<List<T>> byCursor(Function<@Nullable T, List<T>> fetchAfter) {
        return new IntFunction<>() {
            private @Nullable T last;

            @Override
            public List<T> apply(int pageNo) {
                List<T> page = fetchAfter.apply(pageNo == 1 ? null : last);
                if (page != null && !page.isEmpty()) {
                    last = page.get(page.size() - 1);
                }
                return page;
            }
        };
    }
}
