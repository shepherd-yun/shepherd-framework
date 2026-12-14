package com.shepherdyun.boot.web.exception;

import com.shepherdyun.boot.web.code.ErrorCode;
import lombok.Getter;

/**
 * 业务异常：携带 {@link ErrorCode}，由全局异常处理翻译成统一 {@code Result}。
 *
 * <p>包装底层异常（SDK、解析器、JWT 库等）时请用带 {@code cause} 的构造器：
 * 响应体只用本异常的 message，cause 只进日志、不会透给调用方；
 * 但丢了它，线上只剩一个错误码，无从判断底层到底哪里出错。
 */
@Getter
public class BizException extends RuntimeException {
    private final ErrorCode errorCode;

    public BizException(ErrorCode errorCode) {
        super(errorCode.getMessage());
        this.errorCode = errorCode;
    }

    public BizException(ErrorCode errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    /**
     * message 取错误码的默认文案，而不是 {@code RuntimeException(Throwable)} 默认的 {@code cause.toString()}——
     * 后者会把底层异常的类名与内部细节带进响应体。
     */
    public BizException(ErrorCode errorCode, Throwable cause) {
        super(errorCode.getMessage(), cause);
        this.errorCode = errorCode;
    }

    public BizException(ErrorCode errorCode, String message, Throwable cause) {
        super(message, cause);
        this.errorCode = errorCode;
    }
}
