package com.shepherdyun.boot.excel;

import com.shepherdyun.boot.web.exception.BizException;

/**
 * 继承 BizException，使 Excel 异常自动落入 GlobalExceptionHandler.handleBiz 的统一 Result 契约。
 * 包装 POI / FastExcel 的底层异常时务必传 cause，否则解析失败将无法排查。
 */
public class ExcelException extends BizException {

    public ExcelException(ExcelErrorCode code, String message) {
        super(code, message);
    }

    public ExcelException(ExcelErrorCode code, String message, Throwable cause) {
        super(code, message, cause);
    }
}
