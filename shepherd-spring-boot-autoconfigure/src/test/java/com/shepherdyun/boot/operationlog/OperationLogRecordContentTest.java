package com.shepherdyun.boot.operationlog;

import com.shepherdyun.boot.audit.AuditorProvider;
import com.shepherdyun.boot.audit.FieldChange;
import com.shepherdyun.boot.audit.OperationLog;
import com.shepherdyun.boot.audit.OperationLogContext;
import com.shepherdyun.boot.audit.OperationLogRecord;
import com.shepherdyun.boot.operationlog.OperationLogFixtures.RecordingRecorder;
import com.shepherdyun.boot.web.code.CommonResultCode;
import com.shepherdyun.boot.web.exception.BizException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OperationLogRecordContentTest {

    record Req(Long id) {
    }

    static final FieldChange STATUS = new FieldChange("status", "状态", "1", "2");
    static final FieldChange STOCK = new FieldChange("stock", "库存", "9", "8");

    static class StockService {
        @OperationLog(module = "库存", action = "扣减", bizId = "#skuId")
        public void deduct(Long skuId) {
            OperationLogContext.changes(List.of(STOCK));
        }
    }

    static class OrderService {
        private final StockService stock;

        OrderService(StockService stock) {
            this.stock = stock;
        }

        @OperationLog(module = "订单", action = "修改", bizId = "#req.id")
        public void update(Req req) {
            OperationLogContext.changes(List.of(STATUS));
        }

        @OperationLog(module = "订单", action = "新增", bizId = "#result")
        public Long create() {
            return 99L;
        }

        @OperationLog(module = "订单", action = "下单", bizId = "#req.id")
        public void place(Req req) {
            stock.deduct(5L);
            OperationLogContext.changes(List.of(STATUS));
        }

        @OperationLog(module = "订单", action = "修改")
        public void fail(RuntimeException ex) {
            OperationLogContext.changes(List.of(STATUS));
            throw ex;
        }

        @OperationLog(module = "订单", action = "查看")
        public void touch() {
        }
    }

    private final AtomicReference<Long> currentUser = new AtomicReference<>(7L);

    private final ApplicationContextRunner runner = OperationLogFixtures.runner()
            .withBean(AuditorProvider.class, () -> () -> Optional.ofNullable(currentUser.get()))
            .withBean(StockService.class)
            .withBean(OrderService.class);

    @AfterEach
    void clearThreadState() {
        RequestContextHolder.resetRequestAttributes();
        MDC.clear();
    }

    @Test
    void record_carries_module_action_biz_id_operator_and_changes() {
        runner.run(ctx -> {
            ctx.getBean(OrderService.class).update(new Req(42L));

            OperationLogRecord record = ctx.getBean(RecordingRecorder.class).only();
            assertThat(record.module()).isEqualTo("订单");
            assertThat(record.action()).isEqualTo("修改");
            assertThat(record.bizId()).isEqualTo("42");
            assertThat(record.operatorId()).isEqualTo(7L);
            assertThat(record.success()).isTrue();
            assertThat(record.errorMessage()).isNull();
            assertThat(record.occurredAt()).isNotNull();
            assertThat(record.duration()).isPositive();
            assertThat(record.changes()).containsExactly(STATUS);
        });
    }

    @Test
    void biz_id_can_come_from_the_return_value() {
        runner.run(ctx -> {
            ctx.getBean(OrderService.class).create();

            assertThat(ctx.getBean(RecordingRecorder.class).only().bizId()).isEqualTo("99");
        });
    }

    @Test
    void biz_id_evaluation_failure_does_not_break_the_business() {
        runner.run(ctx -> {
            ctx.getBean(OrderService.class).update(null);

            OperationLogRecord record = ctx.getBean(RecordingRecorder.class).only();
            assertThat(record.bizId()).isNull();
            assertThat(record.success()).isTrue();
        });
    }

    @Test
    void request_details_and_trace_id_are_captured() {
        MockHttpServletRequest request = new MockHttpServletRequest("PUT", "/orders/42");
        request.addHeader("X-Forwarded-For", "10.1.2.3");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        MDC.put("traceId", "t-1");

        runner.run(ctx -> {
            ctx.getBean(OrderService.class).touch();

            OperationLogRecord record = ctx.getBean(RecordingRecorder.class).only();
            assertThat(record.clientIp()).isEqualTo("10.1.2.3");
            assertThat(record.requestMethod()).isEqualTo("PUT");
            assertThat(record.requestUri()).isEqualTo("/orders/42");
            assertThat(record.traceId()).isEqualTo("t-1");
        });
    }

    @Test
    void request_details_are_null_outside_a_request() {
        runner.run(ctx -> {
            ctx.getBean(OrderService.class).touch();

            OperationLogRecord record = ctx.getBean(RecordingRecorder.class).only();
            assertThat(record.clientIp()).isNull();
            assertThat(record.requestMethod()).isNull();
            assertThat(record.requestUri()).isNull();
            assertThat(record.traceId()).isNull();
        });
    }

    /** 登录接口进入时还没有登录态，方法执行完才有。 */
    @Test
    void operator_is_resolved_again_at_the_end_when_absent_at_the_start() {
        currentUser.set(null);
        runner.withBean(LoginService.class, () -> new LoginService(currentUser)).run(ctx -> {
            ctx.getBean(LoginService.class).login();

            assertThat(ctx.getBean(RecordingRecorder.class).only().operatorId()).isEqualTo(8L);
        });
    }

    static class LoginService {
        private final AtomicReference<Long> currentUser;

        LoginService(AtomicReference<Long> currentUser) {
            this.currentUser = currentUser;
        }

        @OperationLog(module = "账号", action = "登录")
        public void login() {
            currentUser.set(8L);
        }
    }

    /** 其他异常的 message 可能带 SQL、连接串，不能进日志表。 */
    @Test
    void biz_exception_keeps_its_message_and_others_only_their_class_name() {
        runner.run(ctx -> {
            OrderService orders = ctx.getBean(OrderService.class);
            RuntimeException biz = new BizException(CommonResultCode.RATE_LIMITED, "订单已关闭");
            RuntimeException other = new IllegalStateException("select * from t_order");

            assertThatThrownBy(() -> orders.fail(biz)).isSameAs(biz);
            assertThatThrownBy(() -> orders.fail(other)).isSameAs(other);

            assertThat(ctx.getBean(RecordingRecorder.class).records)
                    .extracting(OperationLogRecord::success, OperationLogRecord::errorMessage)
                    .containsExactly(
                            org.assertj.core.groups.Tuple.tuple(false, "订单已关闭"),
                            org.assertj.core.groups.Tuple.tuple(false, "java.lang.IllegalStateException"));
        });
    }

    @Test
    void nested_calls_produce_separate_records() {
        runner.run(ctx -> {
            ctx.getBean(OrderService.class).place(new Req(42L));

            assertThat(ctx.getBean(RecordingRecorder.class).records)
                    .extracting(OperationLogRecord::bizId, OperationLogRecord::changes)
                    .containsExactly(
                            org.assertj.core.groups.Tuple.tuple("5", List.of(STOCK)),
                            org.assertj.core.groups.Tuple.tuple("42", List.of(STATUS)));
        });
    }

    @Test
    void changes_from_a_failed_call_do_not_leak_into_the_next_one() {
        runner.run(ctx -> {
            OrderService orders = ctx.getBean(OrderService.class);
            assertThatThrownBy(() -> orders.fail(new IllegalStateException()));
            orders.touch();

            assertThat(ctx.getBean(RecordingRecorder.class).records.getLast().changes()).isEmpty();
        });
    }
}
