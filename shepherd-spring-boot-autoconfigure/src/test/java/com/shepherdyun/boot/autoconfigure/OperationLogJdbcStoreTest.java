package com.shepherdyun.boot.autoconfigure;

import com.shepherdyun.boot.audit.FieldChange;
import com.shepherdyun.boot.audit.OperationLog;
import com.shepherdyun.boot.audit.OperationLogContext;
import com.shepherdyun.boot.audit.OperationLogRecord;
import com.shepherdyun.boot.audit.OperationLogRecorder;
import com.shepherdyun.boot.operationlog.JdbcOperationLogRecorder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.aop.AopAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceInitializationAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/** 内置 JDBC 存储。用 H2 的兼容模式真正执行附带的建表脚本与插入语句，保证两者的列始终对得上。 */
class OperationLogJdbcStoreTest {

    private static final String SCHEMA = "classpath:com/shepherdyun/boot/operationlog/schema-%s.sql";

    static class OrderService {
        private final JdbcTemplate jdbc;

        OrderService(JdbcTemplate jdbc) {
            this.jdbc = jdbc;
        }

        @Transactional
        @OperationLog(module = "订单", action = "修改", bizId = "#id")
        public void update(Long id) {
            insertOrder(id);
            OperationLogContext.changes(List.of(new FieldChange("status", "状态", "待支付", "已支付")));
        }

        @Transactional
        @OperationLog(module = "订单", action = "修改", bizId = "#id")
        public void fail(Long id) {
            insertOrder(id);
            throw new IllegalStateException("boom");
        }

        @Transactional
        @OperationLog(module = "订单", action = "修改", bizId = "#id")
        public void updateWithRejectedLog(Long id) {
            insertOrder(id);
            // 不用 DDL：H2 的 DDL 会隐式提交，看不出回滚
            OperationLogContext.changes(List.of(new FieldChange("reject", "", null, null)));
        }

        private void insertOrder(Long id) {
            jdbc.update("INSERT INTO orders (id) VALUES (?)", id);
        }
    }

    private static ApplicationContextRunner runner(String mode) {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ShepherdOperationLogAutoConfiguration.class,
                        AopAutoConfiguration.class, TransactionAutoConfiguration.class,
                        DataSourceAutoConfiguration.class, DataSourceInitializationAutoConfiguration.class,
                        DataSourceTransactionManagerAutoConfiguration.class, JdbcTemplateAutoConfiguration.class))
                .withPropertyValues("shepherd.operation-log.store=jdbc",
                        "spring.datasource.url=jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=" + mode
                                + ";DATABASE_TO_LOWER=TRUE");
    }

    private static ApplicationContextRunner withSchema() {
        return runner("PostgreSQL").withPropertyValues(
                "spring.sql.init.schema-locations=" + SCHEMA.formatted("postgresql"));
    }

    @ParameterizedTest
    @CsvSource({"PostgreSQL,postgresql", "MySQL,mysql"})
    void bundled_schema_accepts_every_recorded_field(String mode, String platform) {
        Instant occurredAt = Instant.parse("2026-01-02T03:04:05.123456Z");
        runner(mode).withPropertyValues("spring.sql.init.schema-locations=" + SCHEMA.formatted(platform)).run(ctx -> {
            ctx.getBean(OperationLogRecorder.class).record(new OperationLogRecord("订单", "修改", "1001", 7L,
                    occurredAt, Duration.ofMillis(12), true, null, "10.0.0.1", "PUT", "/orders/1001", "trace",
                    List.of(new FieldChange("status", "状态", "待支付", "已支付"))));

            Map<String, Object> row = onlyRow(ctx.getBean(JdbcTemplate.class));
            assertThat(row)
                    .containsEntry("module", "订单").containsEntry("action", "修改")
                    .containsEntry("biz_id", "1001").containsEntry("operator_id", 7L)
                    .containsEntry("duration_ms", 12L).containsEntry("error_message", null)
                    .containsEntry("client_ip", "10.0.0.1").containsEntry("request_method", "PUT")
                    .containsEntry("request_uri", "/orders/1001").containsEntry("trace_id", "trace");
            assertThat(row.get("id")).isNotNull();
            assertThat(ctx.getBean(JdbcTemplate.class).queryForObject(
                    "SELECT occurred_at FROM sys_operation_log", Timestamp.class).toInstant()).isEqualTo(occurredAt);
            assertThat(ctx.getBean(JdbcTemplate.class).queryForObject(
                    "SELECT changes FROM sys_operation_log", String.class)).isEqualTo(
                    "[{\"field\":\"status\",\"label\":\"状态\",\"oldValue\":\"待支付\",\"newValue\":\"已支付\"}]");
        });
    }

    @Test
    void success_log_commits_with_the_business_change() {
        withOrders().run(ctx -> {
            ctx.getBean(OrderService.class).update(1L);

            JdbcTemplate jdbc = ctx.getBean(JdbcTemplate.class);
            assertThat(onlyRow(jdbc)).containsEntry("success", true).containsEntry("biz_id", "1");
            assertThat(orderCount(jdbc)).isOne();
        });
    }

    @Test
    void failure_log_survives_the_business_rollback() {
        withOrders().run(ctx -> {
            assertThatThrownBy(() -> ctx.getBean(OrderService.class).fail(1L)).hasMessage("boom");

            JdbcTemplate jdbc = ctx.getBean(JdbcTemplate.class);
            assertThat(onlyRow(jdbc)).containsEntry("success", false)
                    .containsEntry("error_message", IllegalStateException.class.getName());
            assertThat(orderCount(jdbc)).isZero();
        });
    }

    @Test
    void failed_log_insert_rolls_back_the_business_change() {
        withOrders().run(ctx -> {
            JdbcTemplate jdbc = ctx.getBean(JdbcTemplate.class);
            jdbc.execute("ALTER TABLE sys_operation_log ADD CONSTRAINT no_reject CHECK (changes NOT LIKE '%reject%')");

            assertThatThrownBy(() -> ctx.getBean(OrderService.class).updateWithRejectedLog(1L)).isNotNull();

            assertThat(orderCount(jdbc)).isZero();
        });
    }

    /** X-Forwarded-For、URI 由客户端控制，超长若报错，发个长请求头就能让业务回滚。 */
    @Test
    void overlong_values_are_truncated_instead_of_failing_the_business() {
        String overlong = "长".repeat(5000);
        withSchema().run(ctx -> {
            ctx.getBean(OperationLogRecorder.class).record(new OperationLogRecord(overlong, overlong, overlong, null,
                    Instant.now(), Duration.ZERO, false, overlong, overlong, overlong, overlong, overlong, List.of()));

            Map<String, Object> row = onlyRow(ctx.getBean(JdbcTemplate.class));
            assertThat((String) row.get("client_ip")).hasSize(64);
            assertThat((String) row.get("request_uri")).hasSize(1000);
            assertThat((String) row.get("error_message")).hasSize(1000);
        });
    }

    @Test
    void missing_table_fails_startup_and_names_the_scripts() {
        runner("PostgreSQL").run(ctx -> assertThat(ctx.getStartupFailure())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("sys_operation_log")
                .hasMessageContaining("schema-postgresql.sql")
                .hasMessageContaining("schema-mysql.sql"));
    }

    @Test
    void missing_jdbc_template_fails_startup() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ShepherdOperationLogAutoConfiguration.class))
                .withPropertyValues("shepherd.operation-log.store=jdbc")
                .run(ctx -> assertThat(ctx.getStartupFailure()).rootCause()
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessageContaining("JdbcTemplate"));
    }

    @Test
    void missing_spring_jdbc_fails_startup_with_the_same_guidance() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ShepherdOperationLogAutoConfiguration.class))
                .withClassLoader(new FilteredClassLoader("org.springframework.jdbc"))
                .withPropertyValues("shepherd.operation-log.store=jdbc")
                .run(ctx -> assertThat(ctx.getStartupFailure()).rootCause()
                        .hasMessageContaining("spring-boot-starter-jdbc"));
    }

    @Test
    void store_is_not_used_unless_configured() {
        withSchema().withPropertyValues("shepherd.operation-log.store=").run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx).doesNotHaveBean(OperationLogRecorder.class);
        });
    }

    /** 自己写了 recorder 就不需要内置表，也不能因为没建表而启动失败。 */
    @Test
    void downstream_recorder_takes_over() {
        runner("PostgreSQL").withBean("custom", OperationLogRecorder.class, () -> mock(OperationLogRecorder.class))
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    assertThat(ctx).hasSingleBean(OperationLogRecorder.class);
                    assertThat(ctx).doesNotHaveBean(JdbcOperationLogRecorder.class);
                });
    }

    private static ApplicationContextRunner withOrders() {
        return withSchema().withBean(OrderService.class).withInitializer(ctx ->
                ctx.addApplicationListener(event -> {
                    if (event instanceof org.springframework.context.event.ContextRefreshedEvent) {
                        ctx.getBean(JdbcTemplate.class).execute("CREATE TABLE orders (id BIGINT PRIMARY KEY)");
                    }
                }));
    }

    private static Map<String, Object> onlyRow(JdbcTemplate jdbc) {
        return jdbc.queryForMap("SELECT * FROM sys_operation_log");
    }

    private static int orderCount(JdbcTemplate jdbc) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM orders", Integer.class);
    }
}
