package com.shepherdyun.boot.excel;

import java.util.List;

/**
 * 导入过程的旁路观察者，供异步任务这类「要进度、要全量错误」的调用方使用。
 *
 * <p>全量错误走回调而不放进 {@link ExcelImportResult}：后者会直接作为接口响应返回，
 * 必须按 {@code shepherd.excel.inline-error-limit} 截断，否则几万条错误会撑爆响应体。
 */
public interface ExcelImportObserver {

    /**
     * 每读满一批（{@code shepherd.excel.batch-size}）行触发一次，末尾不足一批的不触发。
     *
     * @param processed 已读取的数据行数，含校验不通过的行
     */
    default void onProgress(long processed) {
    }

    /** 解析完成后触发一次，给出未截断的全部错误；没有错误时是空列表。 */
    default void onErrors(List<ExcelRowError> allErrors) {
    }
}
