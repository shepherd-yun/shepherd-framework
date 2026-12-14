package com.shepherdyun.boot.web.advice;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.shepherdyun.boot.web.code.CommonResultCode;
import com.shepherdyun.boot.web.exception.BizException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class GlobalExceptionHandlerTest {

    record Payload(String name) {
    }

    @RestController
    static class ProbeController {
        @GetMapping("/boom")
        String boom() { throw new BizException(CommonResultCode.NOT_FOUND); }

        @GetMapping("/typed")
        String typed(@RequestParam int size) { return "ok" + size; }

        @GetMapping("/required")
        String required(@RequestParam String name) { return "ok" + name; }

        @PostMapping("/body")
        String body(@RequestBody Payload payload) { return "ok" + payload.name(); }

        @GetMapping("/wrapped-4xx")
        String wrapped4xx() {
            throw new BizException(CommonResultCode.TOKEN_INVALID, new IllegalArgumentException("签名不匹配-内部细节"));
        }

        @GetMapping("/wrapped-5xx")
        String wrapped5xx() {
            throw new BizException(CommonResultCode.SYSTEM_ERROR, "存储暂不可用",
                    new IllegalStateException("连接被拒绝-内部细节"));
        }

        @GetMapping("/unknown")
        String unknown() { throw new IllegalStateException("未预期的内部错误"); }
    }

    private ListAppender<ILoggingEvent> appender;
    private Logger logger;

    @BeforeEach
    void attachAppender() {
        logger = (Logger) LoggerFactory.getLogger(GlobalExceptionHandler.class);
        appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(Level.DEBUG);
    }

    @AfterEach
    void detachAppender() {
        logger.detachAppender(appender);
    }

    private ILoggingEvent onlyEvent() {
        assertThat(appender.list).hasSize(1);
        return appender.list.get(0);
    }

    private MockMvc mvc() {
        return MockMvcBuilders
                .standaloneSetup(new ProbeController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void biz_exception_keeps_its_own_code() throws Exception {
        mvc().perform(get("/boom"))
             .andExpect(status().isOk())
             .andExpect(jsonPath("$.code").value(40400));
    }

    @Test
    void type_mismatch_is_reported_as_param_type_mismatch() throws Exception {
        mvc().perform(get("/typed").param("size", "not-a-number"))
             .andExpect(status().isOk())
             .andExpect(jsonPath("$.code").value(40002));
    }

    @Test
    void missing_required_param_is_reported_as_bad_request() throws Exception {
        mvc().perform(get("/required"))
             .andExpect(status().isOk())
             .andExpect(jsonPath("$.code").value(40000));
    }

    @Test
    void unreadable_body_is_reported_as_body_unreadable() throws Exception {
        mvc().perform(post("/body")
                     .contentType(MediaType.APPLICATION_JSON)
                     .content("{ this is not json "))
             .andExpect(status().isOk())
             .andExpect(jsonPath("$.code").value(40001));
    }

    @Test
    void method_not_supported_is_reported_as_method_not_allowed() throws Exception {
        mvc().perform(post("/boom"))
             .andExpect(status().isOk())
             .andExpect(jsonPath("$.code").value(40500));
    }

    @Test
    void unknown_exception_falls_back_to_system_error() throws Exception {
        mvc().perform(get("/unknown"))
             .andExpect(status().isOk())
             .andExpect(jsonPath("$.code").value(50000));
    }

    @Test
    void unknown_exception_does_not_leak_internal_message() throws Exception {
        // 兜底分支必须回固定文案，不能把内部异常 message 透给调用方
        mvc().perform(get("/unknown"))
             .andExpect(jsonPath("$.message").value(CommonResultCode.SYSTEM_ERROR.getMessage()));
    }

    @Test
    void biz_exception_without_cause_logs_one_warn_line_without_stack() throws Exception {
        mvc().perform(get("/boom"));

        ILoggingEvent event = onlyEvent();
        assertThat(event.getLevel()).isEqualTo(Level.WARN);
        assertThat(event.getThrowableProxy()).isNull();
    }

    @Test
    void wrapped_4xx_logs_cause_summary_without_stack() throws Exception {
        // 4xx 可被外部批量触发（伪造 token），打栈会刷屏；一行摘要足以区分失败类型
        mvc().perform(get("/wrapped-4xx"));

        ILoggingEvent event = onlyEvent();
        assertThat(event.getLevel()).isEqualTo(Level.WARN);
        assertThat(event.getThrowableProxy()).isNull();
        assertThat(event.getFormattedMessage())
                .contains("IllegalArgumentException")
                .contains("签名不匹配-内部细节");
    }

    @Test
    void wrapped_5xx_logs_error_with_full_stack() throws Exception {
        mvc().perform(get("/wrapped-5xx"));

        ILoggingEvent event = onlyEvent();
        assertThat(event.getLevel()).isEqualTo(Level.ERROR);
        assertThat(event.getThrowableProxy()).isNotNull();
        assertThat(event.getThrowableProxy().getCause().getClassName())
                .isEqualTo(IllegalStateException.class.getName());
    }

    @Test
    void cause_never_leaks_into_response_body() throws Exception {
        mvc().perform(get("/wrapped-4xx"))
             .andExpect(jsonPath("$.code").value(40101))
             .andExpect(jsonPath("$.message").value(CommonResultCode.TOKEN_INVALID.getMessage()));
        mvc().perform(get("/wrapped-5xx"))
             .andExpect(jsonPath("$.code").value(50000))
             .andExpect(jsonPath("$.message").value("存储暂不可用"));
    }
}
