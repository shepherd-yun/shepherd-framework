package com.shepherdyun.boot.autoconfigure;

import com.shepherdyun.boot.audit.OperationLog;
import com.shepherdyun.boot.audit.OperationLogRecord;
import com.shepherdyun.boot.audit.OperationLogRecorder;
import com.shepherdyun.boot.operationlog.OperationLogInnerAspect;
import com.shepherdyun.boot.operationlog.OperationLogOuterAspect;
import com.shepherdyun.boot.operationlog.OperationLogStartupValidator;
import com.shepherdyun.boot.operationlog.OperationLogSupport;
import com.shepherdyun.boot.web.exception.BizException;
import com.shepherdyun.boot.web.ratelimit.RateLimit;
import com.shepherdyun.boot.web.ratelimit.RateLimitAspect;
import com.shepherdyun.boot.web.ratelimit.RepeatSubmit;
import com.shepherdyun.boot.web.ratelimit.RepeatSubmitAspect;
import org.junit.jupiter.api.Test;
import org.springframework.aop.support.AopUtils;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.aop.AopAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** 用非 Web 的 runner：操作日志不要求 Web 环境，定时任务应用也能用。 */
class ShepherdOperationLogAutoConfigurationTest {

    static class AnnotatedService {
        @OperationLog(module = "订单", action = "修改", bizId = "#id")
        public void update(Long id) {
        }
    }

    static class PlainService {
        public void update() {
        }
    }

    static class BadExpressionService {
        @OperationLog(module = "订单", action = "修改", bizId = "#req.")
        public void update() {
        }
    }

    static class LimitedService {
        @RateLimit(count = 1, dimension = RateLimit.Dimension.GLOBAL)
        @OperationLog(module = "订单", action = "修改")
        public void limited() {
        }

        @RepeatSubmit
        @OperationLog(module = "订单", action = "修改")
        public void repeated() {
        }
    }

    static class TransactionalRecorder implements OperationLogRecorder {
        @Override
        @Transactional
        public void record(OperationLogRecord record) {
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class LazyAnnotatedConfig {
        @Bean
        @Lazy
        AnnotatedService lazyService() {
            throw new AssertionError("启动检查不应实例化懒加载 Bean");
        }
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ShepherdOperationLogAutoConfiguration.class,
                    AopAutoConfiguration.class, TransactionAutoConfiguration.class));

    /** 注解写了却没人保存，等于静默丢审计日志，必须在启动时暴露。 */
    @Test
    void annotated_method_without_a_recorder_fails_startup() {
        runner.withBean(AnnotatedService.class).run(ctx ->
                assertThat(ctx.getStartupFailure())
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessageContaining("AnnotatedService.update")
                        .hasMessageContaining("OperationLogRecorder")
                        .hasMessageContaining("shepherd.operation-log.enabled=false"));
    }

    /** starter-web 的所有使用方都会带上本配置，没用到操作日志的不能被迫实现 recorder。 */
    @Test
    void application_without_annotated_methods_starts_without_a_recorder() {
        runner.withBean(PlainService.class).run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx).hasSingleBean(OperationLogStartupValidator.class);
        });
    }

    @Test
    void annotated_method_with_a_recorder_is_recorded() {
        OperationLogRecorder recorder = mock(OperationLogRecorder.class);
        runner.withBean(AnnotatedService.class)
              .withBean(OperationLogRecorder.class, () -> recorder)
              .run(ctx -> {
                  ctx.getBean(AnnotatedService.class).update(1L);
                  verify(recorder).record(any());
              });
    }

    @Test
    void invalid_biz_id_expression_fails_startup() {
        runner.withBean(BadExpressionService.class)
              .withBean(OperationLogRecorder.class, () -> mock(OperationLogRecorder.class))
              .run(ctx -> assertThat(ctx.getStartupFailure())
                      .isInstanceOf(IllegalStateException.class)
                      .hasMessageContaining("BadExpressionService.update")
                      .hasMessageContaining("#req."));
    }

    @Test
    void lazy_bean_is_checked_without_being_instantiated() {
        runner.withUserConfiguration(LazyAnnotatedConfig.class).run(ctx ->
                assertThat(ctx.getStartupFailure())
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessageContaining("AnnotatedService.update"));
    }

    @Test
    void disabled_property_registers_nothing() {
        runner.withBean(AnnotatedService.class)
              .withPropertyValues("shepherd.operation-log.enabled=false")
              .run(ctx -> {
                  assertThat(ctx).hasNotFailed();
                  assertThat(ctx).doesNotHaveBean(OperationLogOuterAspect.class);
                  assertThat(ctx).doesNotHaveBean(OperationLogInnerAspect.class);
                  assertThat(ctx).doesNotHaveBean(OperationLogStartupValidator.class);
              });
    }

    @Test
    void downstream_aspect_takes_over() {
        OperationLogOuterAspect custom = new OperationLogOuterAspect(mock(OperationLogSupport.class));
        runner.withBean("customOuterAspect", OperationLogOuterAspect.class, () -> custom).run(ctx -> {
            assertThat(ctx).hasSingleBean(OperationLogOuterAspect.class);
            assertThat(ctx).hasBean("customOuterAspect");
        });
    }

    /** 切面若直接注入 recorder，会把它提前到代理机制就绪之前创建，@Transactional 静默失效。 */
    @Test
    void recorder_is_still_eligible_for_proxying() {
        runner.withBean(AnnotatedService.class)
              .withBean(PlatformTransactionManager.class, () -> mock(PlatformTransactionManager.class))
              .withBean(TransactionalRecorder.class)
              .run(ctx -> assertThat(AopUtils.isAopProxy(ctx.getBean(OperationLogRecorder.class))).isTrue());
    }

    /** 被拒绝的请求若也写日志，刷接口就变成了刷库。 */
    @Test
    void rate_limited_or_repeated_call_is_not_recorded() {
        OperationLogRecorder recorder = mock(OperationLogRecorder.class);
        runner.withBean(LimitedService.class)
              .withBean(OperationLogRecorder.class, () -> recorder)
              .withBean(RateLimitAspect.class, () -> new RateLimitAspect((key, window) -> 2L))
              .withBean(RepeatSubmitAspect.class,
                        () -> new RepeatSubmitAspect((key, ttl) -> false, JsonMapper.builder().build()))
              .run(ctx -> {
                  LimitedService service = ctx.getBean(LimitedService.class);
                  assertThatThrownBy(service::limited).isInstanceOf(BizException.class);
                  assertThatThrownBy(service::repeated).isInstanceOf(BizException.class);
                  verify(recorder, never()).record(any());
              });
    }
}
