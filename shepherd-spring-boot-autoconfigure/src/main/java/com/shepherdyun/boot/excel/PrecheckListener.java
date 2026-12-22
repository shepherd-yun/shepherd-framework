package com.shepherdyun.boot.excel;

import org.apache.fesod.sheet.context.AnalysisContext;
import org.apache.fesod.sheet.metadata.data.ReadCellData;
import org.apache.fesod.sheet.read.listener.ReadListener;

import java.util.Map;

/**
 * 导入前的预检：表头、行数上限、单元格类型转换，任一不过就在写入任何数据之前整份拒绝。
 *
 * <p>类型转换不用写代码——按同一个 DTO 解析一遍，转不动的单元格 Fesod 自己会抛。
 */
class PrecheckListener<T> implements ReadListener<T> {

    private final int maxRows;
    private long rows;

    PrecheckListener(int maxRows) {
        this.maxRows = maxRows;
    }

    @Override
    public void invokeHead(Map<Integer, ReadCellData<?>> headMap, AnalysisContext context) {
        ImportHeadCheck.check(headMap, context);
    }

    @Override
    public void invoke(T data, AnalysisContext context) {
        if (++rows > maxRows) {
            throw new ExcelException(ExcelErrorCode.TOO_MANY_ROWS,
                    "导入行数超出上限 " + maxRows + "，本次未导入任何数据，请拆分文件后重试");
        }
    }

    @Override
    public void doAfterAllAnalysed(AnalysisContext context) {
    }
}
