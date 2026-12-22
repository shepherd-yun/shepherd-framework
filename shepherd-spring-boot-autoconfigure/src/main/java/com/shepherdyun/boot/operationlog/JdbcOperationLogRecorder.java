package com.shepherdyun.boot.operationlog;

import com.shepherdyun.boot.audit.OperationLogRecord;
import com.shepherdyun.boot.audit.OperationLogRecorder;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Timestamp;

/**
 * 内置的操作日志存储，写入 {@code sys_operation_log} 表，由 {@code shepherd.operation-log.store=jdbc} 开启。
 *
 * <p>用 JdbcTemplate 而不是 MyBatis Mapper：不依赖下游的 Mapper 扫描，多租户、数据权限插件也不会改写这条
 * 插入语句；它仍使用当前事务绑定的连接，与业务同一事务。
 *
 * <p>启动时检查表结构：成功日志失败会让业务回滚，缺表若拖到运行期，所有带注解的操作都会失败。
 */
public class JdbcOperationLogRecorder implements OperationLogRecorder, SmartInitializingSingleton {

    private static final String COLUMNS = "module, action, biz_id, operator_id, occurred_at, duration_ms, success, "
            + "error_message, client_ip, request_method, request_uri, trace_id, changes";
    private static final String INSERT = "INSERT INTO sys_operation_log (" + COLUMNS
            + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
    private static final String CHECK = "SELECT " + COLUMNS + " FROM sys_operation_log WHERE 1 = 0";

    private final JdbcTemplate jdbcTemplate;

    /** 不用容器里的 JsonMapper：下游可能改了命名策略，库里的格式不能随之变化。 */
    private final JsonMapper jsonMapper = JsonMapper.builder().build();

    public JdbcOperationLogRecorder(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /** 放在所有单例就绪之后，Flyway 等迁移此时已经执行完。 */
    @Override
    public void afterSingletonsInstantiated() {
        try {
            jdbcTemplate.query(CHECK, rs -> { });
        } catch (BadSqlGrammarException e) {
            throw new IllegalStateException("shepherd.operation-log.store=jdbc 需要 sys_operation_log 表，"
                    + "但查询失败：表不存在、缺列或没有查询权限（具体见 cause）。请选择其一："
                    + "1) 执行 shepherd-spring-boot-autoconfigure jar 内 com/shepherdyun/boot/operationlog/ 下的 "
                    + "schema-postgresql.sql 或 schema-mysql.sql 建表；"
                    + "2) 去掉该配置，自行实现 OperationLogRecorder", e);
        }
    }

    @Override
    public void record(OperationLogRecord r) {
        jdbcTemplate.update(INSERT,
                truncate(r.module(), 64), truncate(r.action(), 64), truncate(r.bizId(), 128), r.operatorId(),
                Timestamp.from(r.occurredAt()), r.duration().toMillis(), r.success(),
                truncate(r.errorMessage(), 1000), truncate(r.clientIp(), 64), truncate(r.requestMethod(), 16),
                truncate(r.requestUri(), 1000), truncate(r.traceId(), 128),
                jsonMapper.writeValueAsString(r.changes()));
    }

    /**
     * 按建表脚本的列宽截断。请求头、URI 由客户端控制，超长若报错，业务就会被一个长请求头弄回滚。
     * 不从代理对中间切开，否则半个字符会被数据库拒绝。
     */
    private static @Nullable String truncate(@Nullable String value, int max) {
        if (value == null || value.length() <= max) {
            return value;
        }
        return value.substring(0, Character.isHighSurrogate(value.charAt(max - 1)) ? max - 1 : max);
    }
}
