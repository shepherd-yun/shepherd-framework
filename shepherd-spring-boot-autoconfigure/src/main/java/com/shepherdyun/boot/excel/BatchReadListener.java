package com.shepherdyun.boot.excel;

import org.apache.fesod.sheet.context.AnalysisContext;
import org.apache.fesod.sheet.metadata.data.ReadCellData;
import org.apache.fesod.sheet.read.listener.ReadListener;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.LongConsumer;

/**
 * 分批消费 + 逐行校验 + 错误收集。
 *
 * <p>回调抛异常时该批整体计失败但解析继续——单批写库失败不该让用户丢掉整个文件的解析结果。
 * 事务边界由业务方在回调实现上掌握，语义是「每批一个事务」，失败批次不回滚已提交的批次。
 */
class BatchReadListener<T> implements ReadListener<T> {

    private final Consumer<List<T>> consumer;
    private final @Nullable Validator validator;
    private final int batchSize;
    private final int maxRows;
    /** 每读满一批行回调一次已读行数。按读取行数而非入库批次触发，整批校验不通过时进度也会走。 */
    private final LongConsumer progress;

    private final List<T> buffer;
    /** 与 buffer 平行：缓冲中每条数据对应的 Excel 行号，用于回调失败时定位。 */
    private final List<Integer> bufferRowNums;
    private final List<ExcelRowError> errors = new ArrayList<>();

    private long total;
    private long succeeded;

    BatchReadListener(Consumer<List<T>> consumer, @Nullable Validator validator,
                      int batchSize, int maxRows, LongConsumer progress) {
        this.consumer = consumer;
        this.validator = validator;
        // batch-size 配成 0 时按逐行提交处理，也避免进度取模除零
        this.batchSize = Math.max(1, batchSize);
        this.maxRows = maxRows;
        this.progress = progress;
        this.buffer = new ArrayList<>(batchSize);
        this.bufferRowNums = new ArrayList<>(batchSize);
    }

    @Override
    public void invoke(T data, AnalysisContext context) {
        if (total >= maxRows) {
            throw new ExcelException(ExcelErrorCode.TOO_MANY_ROWS,
                    "导入行数超出上限 " + maxRows + "，请拆分文件后重试");
        }
        total++;
        // 取真实行号而不是按 total 推算：Fesod 跳过空行时不回调，表头也可能不止一行
        accept(data, context.readRowHolder().getRowIndex() + 1);
        if (total % batchSize == 0) {
            progress.accept(total);
        }
    }

    private void accept(T data, int rowNum) {
        if (validator != null) {
            Set<ConstraintViolation<T>> violations = validator.validate(data);
            if (!violations.isEmpty()) {
                for (ConstraintViolation<T> v : violations) {
                    errors.add(new ExcelRowError(rowNum,
                            v.getPropertyPath().toString(), v.getMessage()));
                }
                return;
            }
        }

        buffer.add(data);
        bufferRowNums.add(rowNum);
        if (buffer.size() >= batchSize) {
            flush();
        }
    }

    @Override
    public void invokeHead(Map<Integer, ReadCellData<?>> headMap, AnalysisContext context) {
        ImportHeadCheck.check(headMap, context);
    }

    @Override
    public void doAfterAllAnalysed(AnalysisContext context) {
        flush();
    }

    private void flush() {
        if (buffer.isEmpty()) {
            return;
        }
        List<T> batch = List.copyOf(buffer);
        List<Integer> rowNums = List.copyOf(bufferRowNums);
        buffer.clear();
        bufferRowNums.clear();

        try {
            consumer.accept(batch);
            succeeded += batch.size();
        } catch (Exception ex) {
            String message = "入库失败：" + ex.getMessage();
            for (Integer rowNum : rowNums) {
                errors.add(new ExcelRowError(rowNum, "", message));
            }
        }
    }

    long total() {
        return total;
    }

    long succeeded() {
        return succeeded;
    }

    List<ExcelRowError> errors() {
        return List.copyOf(errors);
    }
}
