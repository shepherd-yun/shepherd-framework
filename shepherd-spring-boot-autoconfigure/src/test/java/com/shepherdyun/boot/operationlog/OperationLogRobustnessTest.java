package com.shepherdyun.boot.operationlog;

import com.shepherdyun.boot.audit.OperationLog;
import com.shepherdyun.boot.audit.OperationLogRecord;
import com.shepherdyun.boot.audit.OperationLogRecorder;
import com.shepherdyun.boot.operationlog.OperationLogFixtures.AspectConfig;
import com.shepherdyun.boot.operationlog.OperationLogFixtures.Events;
import com.shepherdyun.boot.operationlog.OperationLogFixtures.RecordingRecorder;
import com.shepherdyun.boot.operationlog.OperationLogFixtures.RecordingTransactionManager;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.constraints.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.aop.AopAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration;
import org.springframework.boot.validation.autoconfigure.ValidationAutoConfiguration;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;
import org.springframework.validation.method.MethodValidationException;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 日志采集不能反过来影响业务，也不能被非法请求或自身递归拖垮。 */
class OperationLogRobustnessTest {

    @Validated
    static class InnerService {
        public void check(@NotNull String name) {
        }
    }

    @Validated
    static class ValidatedService {
        private final InnerService inner;

        ValidatedService(InnerService inner) {
            this.inner = inner;
        }

        @OperationLog(module = "订单", action = "修改")
        public void update(@NotNull Long id) {
        }

        @OperationLog(module = "订单", action = "查询")
        public @NotNull String badReturn() {
            return null;
        }

        @OperationLog(module = "订单", action = "修改")
        public void callInner(String name) {
            inner.check(name);
        }
    }

    static class PlainService {
        @OperationLog(module = "订单", action = "修改")
        public String update() {
            return "ok";
        }

        @OperationLog(module = "订单", action = "修改")
        @Transactional
        public void updateInTransaction() {
        }

        @OperationLog(module = "订单", action = "修改")
        public void fail(RuntimeException ex) {
            throw ex;
        }
    }

    static class LogStore {
        final List<OperationLogRecord> saved = new ArrayList<>();

        @OperationLog(module = "日志", action = "保存")
        @Transactional
        public void save(OperationLogRecord record) {
            saved.add(record);
        }
    }

    static class DelegatingRecorder implements OperationLogRecorder {
        private final ObjectProvider<LogStore> store;
        private int calls;

        DelegatingRecorder(ObjectProvider<LogStore> store) {
            this.store = store;
        }

        @Override
        public void record(OperationLogRecord record) {
            // 设上限：递归防护若失效，失败重试会让耗时指数增长，测试得快速变红而不是卡死
            if (++calls <= 10) {
                store.getObject().save(record);
            }
        }
    }

    static class BrokenRecorder implements OperationLogRecorder {
        @Override
        public void record(OperationLogRecord record) {
            throw new NoClassDefFoundError("driver");
        }
    }

    private final ApplicationContextRunner validated = OperationLogFixtures.runner()
            .withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class))
            .withBean(InnerService.class)
            .withBean(ValidatedService.class);

    @AfterEach
    void clearThreadState() {
        RequestContextHolder.resetRequestAttributes();
    }

    /** 方法校验的 advisor 追加在代理链末尾，处在操作日志之内；不跳过的话，非法请求能刷日志表。 */
    @Test
    void rejected_arguments_are_not_recorded() {
        validated.run(ctx -> {
            assertThatThrownBy(() -> ctx.getBean(ValidatedService.class).update(null))
                    .isInstanceOf(ConstraintViolationException.class);
            assertThat(ctx.getBean(RecordingRecorder.class).records).isEmpty();
        });
        validated.withPropertyValues("spring.validation.method.adapt-constraint-violations=true").run(ctx -> {
            assertThatThrownBy(() -> ctx.getBean(ValidatedService.class).update(null))
                    .isInstanceOf(MethodValidationException.class);
            assertThat(ctx.getBean(RecordingRecorder.class).records).isEmpty();
        });
    }

    /** 方法体已经执行过了，是真实的失败，不能跟着一起跳过。 */
    @Test
    void validation_failures_after_the_method_started_are_still_recorded() {
        for (String adapt : List.of("false", "true")) {
            validated.withPropertyValues("spring.validation.method.adapt-constraint-violations=" + adapt).run(ctx -> {
                ValidatedService service = ctx.getBean(ValidatedService.class);
                assertThatThrownBy(service::badReturn);
                assertThatThrownBy(() -> service.callInner(null));

                assertThat(ctx.getBean(RecordingRecorder.class).records)
                        .extracting(OperationLogRecord::action).containsExactly("查询", "修改");
            });
        }
    }

    /** recorder 委托给一个带注解的 service 时，保存日志又产生日志，会一直递归到栈溢出。 */
    @Test
    void recording_does_not_record_itself() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        TransactionAutoConfiguration.class, AopAutoConfiguration.class))
                .withUserConfiguration(AspectConfig.class)
                .withBean(Events.class)
                .withBean(RecordingTransactionManager.class)
                .withBean(DelegatingRecorder.class)
                .withBean(LogStore.class)
                .withBean(PlainService.class)
                .run(ctx -> {
                    ctx.getBean(PlainService.class).update();
                    ctx.getBean(PlainService.class).updateInTransaction();

                    // LogStore 是 CGLIB 代理，字段要从目标对象上读
                    LogStore target = org.springframework.test.util.AopTestUtils.getTargetObject(ctx.getBean(LogStore.class));
                    assertThat(target.saved).extracting(OperationLogRecord::module).containsExactly("订单", "订单");
                });
    }

    /** 请求对象被容器回收后（常见于把请求上下文带进异步线程），读它会抛异常。 */
    @Test
    void unreadable_request_does_not_stop_the_business() {
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest() {
            @Override
            public String getMethod() {
                throw new IllegalStateException("The request object has been recycled");
            }
        }));

        OperationLogFixtures.runner().withBean(PlainService.class).run(ctx -> {
            assertThat(ctx.getBean(PlainService.class).update()).isEqualTo("ok");
            assertThat(ctx.getBean(RecordingRecorder.class).only().requestMethod()).isNull();
        });
    }

    @Test
    void recorder_error_neither_hides_the_business_exception_nor_breaks_a_finished_call() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AopAutoConfiguration.class))
                .withUserConfiguration(AspectConfig.class)
                .withBean(BrokenRecorder.class)
                .withBean(PlainService.class)
                .run(ctx -> {
                    RuntimeException boom = new IllegalStateException("boom");
                    assertThatThrownBy(() -> ctx.getBean(PlainService.class).fail(boom)).isSameAs(boom);
                    assertThat(ctx.getBean(PlainService.class).update()).isEqualTo("ok");
                });
    }
}
