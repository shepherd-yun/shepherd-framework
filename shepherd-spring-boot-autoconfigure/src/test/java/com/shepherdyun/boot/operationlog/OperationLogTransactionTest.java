package com.shepherdyun.boot.operationlog;

import com.shepherdyun.boot.audit.OperationLog;
import com.shepherdyun.boot.operationlog.OperationLogFixtures.Events;
import com.shepherdyun.boot.operationlog.OperationLogFixtures.RecordingRecorder;
import com.shepherdyun.boot.operationlog.OperationLogFixtures.RecordingTransactionManager;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 钉死写入时机。内层切面能处在事务之内，靠的是「同为最低优先级时事务 advisor 排在 @Aspect 之前」，
 * 这不是 Spring 明文承诺的契约，升级 Spring 后若顺序变了，这里会先变红。
 */
class OperationLogTransactionTest {

    static final RuntimeException BOOM = new IllegalStateException("boom");

    static class OrderService {
        @OperationLog(module = "订单", action = "修改")
        @Transactional
        public void update() {
        }

        @OperationLog(module = "订单", action = "修改")
        @Transactional
        public void fail() {
            throw BOOM;
        }

        @OperationLog(module = "订单", action = "导出")
        @Transactional(readOnly = true)
        public void export() {
        }

        @OperationLog(module = "订单", action = "通知")
        public String withoutTransaction() {
            return "ok";
        }

        @OperationLog(module = "订单", action = "修改")
        @Transactional
        public void rollbackOnly() {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
        }
    }

    static class Caller {
        private final OrderService orders;

        Caller(OrderService orders) {
            this.orders = orders;
        }

        @Transactional
        public void callFailing() {
            orders.fail();
        }
    }

    interface OrderApi {
        void update();
    }

    static class JdkProxiedOrderService implements OrderApi {
        @Override
        @OperationLog(module = "订单", action = "修改")
        @Transactional
        public void update() {
        }
    }

    private final ApplicationContextRunner withoutTm = OperationLogFixtures.runner()
            .withBean(OrderService.class);
    private final ApplicationContextRunner runner = withoutTm
            .withBean(RecordingTransactionManager.class);

    @Test
    void success_is_recorded_inside_the_business_transaction() {
        runner.run(ctx -> {
            ctx.getBean(OrderService.class).update();

            assertThat(ctx.getBean(Events.class)).containsExactly("BEGIN", "record:success", "COMMIT");
        });
    }

    @Test
    void failure_is_recorded_in_a_new_transaction_after_rollback() {
        runner.run(ctx -> {
            assertThatThrownBy(() -> ctx.getBean(OrderService.class).fail()).isSameAs(BOOM);

            assertThat(ctx.getBean(Events.class))
                    .containsExactly("BEGIN", "ROLLBACK", "BEGIN", "record:failure", "COMMIT");
        });
    }

    /** 审计要求改动与日志同生共死：日志写不进去，改动也不能提交。 */
    @Test
    void recorder_failure_rolls_the_business_back() {
        runner.run(ctx -> {
            RuntimeException recorderFailure = new IllegalStateException("log table missing");
            ctx.getBean(RecordingRecorder.class).failure = recorderFailure;

            assertThatThrownBy(() -> ctx.getBean(OrderService.class).update()).isSameAs(recorderFailure);

            // 第一对是业务事务，第二对是尝试补记失败日志；两者都没能提交
            assertThat(ctx.getBean(Events.class)).containsExactly("BEGIN", "ROLLBACK", "BEGIN", "ROLLBACK");
        });
    }

    /** 内层已写过成功日志，但它随提交失败一起没了，必须补一条失败日志。 */
    @Test
    void commit_failure_is_recorded_as_failure() {
        runner.run(ctx -> {
            ctx.getBean(RecordingTransactionManager.class).failNextCommit = true;

            assertThatThrownBy(() -> ctx.getBean(OrderService.class).update())
                    .isInstanceOf(TransactionSystemException.class);

            assertThat(ctx.getBean(Events.class)).containsExactly(
                    "BEGIN", "record:success", "COMMIT_FAILED", "BEGIN", "record:failure", "COMMIT");
        });
    }

    /** 只读事务里 INSERT 会被数据库拒绝。 */
    @Test
    void read_only_transaction_is_recorded_independently() {
        runner.run(ctx -> {
            ctx.getBean(OrderService.class).export();

            assertThat(ctx.getBean(Events.class))
                    .containsExactly("BEGIN", "COMMIT", "BEGIN", "record:success", "COMMIT");
        });
    }

    /** 没有事务时业务已经生效、无从回滚，再让调用方收到错误只会误导。 */
    @Test
    void without_a_transaction_recorder_failure_does_not_break_the_business() {
        runner.run(ctx -> {
            ctx.getBean(RecordingRecorder.class).failure = new IllegalStateException("log table missing");

            assertThat(ctx.getBean(OrderService.class).withoutTransaction()).isEqualTo("ok");
        });
    }

    @Test
    void without_a_transaction_manager_the_record_is_written_directly() {
        withoutTm.run(ctx -> {
            ctx.getBean(OrderService.class).withoutTransaction();

            assertThat(ctx.getBean(Events.class)).containsExactly("record:success");
        });
    }

    @Test
    void failure_inside_a_callers_transaction_survives_the_callers_rollback() {
        runner.withBean(Caller.class).run(ctx -> {
            assertThatThrownBy(() -> ctx.getBean(Caller.class).callFailing()).isSameAs(BOOM);

            assertThat(ctx.getBean(Events.class))
                    .containsExactly("BEGIN", "BEGIN", "record:failure", "COMMIT", "ROLLBACK");
        });
    }

    /** 业务自己标记回滚后正常返回：改动没生效，也就不该在事务外补写成功日志。 */
    @Test
    void rollback_only_leaves_no_independent_success_record() {
        runner.run(ctx -> {
            ctx.getBean(OrderService.class).rollbackOnly();

            assertThat(ctx.getBean(Events.class)).containsExactly("BEGIN", "record:success", "ROLLBACK");
        });
    }

    @Test
    void jdk_proxied_service_is_recorded_too() {
        OperationLogFixtures.runner()
                .withPropertyValues("spring.aop.proxy-target-class=false")
                .withBean(RecordingTransactionManager.class)
                .withBean(JdkProxiedOrderService.class)
                .run(ctx -> {
                    OrderApi api = ctx.getBean(OrderApi.class);
                    assertThat(java.lang.reflect.Proxy.isProxyClass(api.getClass())).isTrue();
                    api.update();

                    assertThat(ctx.getBean(Events.class))
                            .containsExactly("BEGIN", "record:success", "COMMIT");
                });
    }
}
