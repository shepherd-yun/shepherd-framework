package com.shepherdyun.boot.web.exception;

import com.shepherdyun.boot.web.code.CommonResultCode;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class BizExceptionTest {

    @Test
    void cause_only_constructor_uses_error_code_message_not_cause_message() {
        Throwable cause = new IllegalStateException("内部细节：连接串 jdbc://...");
        BizException ex = new BizException(CommonResultCode.SYSTEM_ERROR, cause);

        assertThat(ex.getErrorCode()).isEqualTo(CommonResultCode.SYSTEM_ERROR);
        // 响应体用的是 getMessage()，不能被 Throwable(cause) 的默认行为替换成 cause.toString()
        assertThat(ex.getMessage()).isEqualTo(CommonResultCode.SYSTEM_ERROR.getMessage());
        assertThat(ex.getCause()).isSameAs(cause);
    }

    @Test
    void message_and_cause_constructor_keeps_both() {
        Throwable cause = new IllegalStateException("底层");
        BizException ex = new BizException(CommonResultCode.BAD_REQUEST, "参数不对", cause);

        assertThat(ex.getMessage()).isEqualTo("参数不对");
        assertThat(ex.getCause()).isSameAs(cause);
    }
}
