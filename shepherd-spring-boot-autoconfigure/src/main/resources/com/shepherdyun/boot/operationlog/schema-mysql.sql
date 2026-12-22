-- 操作日志表（MySQL 5.7+），配合 shepherd.operation-log.store=jdbc 使用。复制到项目的迁移脚本里执行。
-- 可以加列（须可空或有默认值）与索引；不要删改已有列，也不要缩短列宽。
CREATE TABLE sys_operation_log (
    id             BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY COMMENT '主键，自增',
    module         VARCHAR(64)  NOT NULL COMMENT '业务模块，如「订单」',
    action         VARCHAR(64)  NOT NULL COMMENT '动作，如「修改」',
    biz_id         VARCHAR(128) COMMENT '业务对象 id，如订单 id；未指定或取不到时为空',
    operator_id    BIGINT COMMENT '操作人 id；取不到登录态时为空',
    occurred_at    DATETIME(6)  NOT NULL COMMENT '方法开始执行的时刻',
    duration_ms    BIGINT       NOT NULL COMMENT '执行耗时，毫秒',
    success        BOOLEAN      NOT NULL COMMENT '是否成功',
    error_message  VARCHAR(1000) COMMENT '失败原因：业务异常为其文案，其他异常只有类名',
    client_ip      VARCHAR(64) COMMENT '客户端 IP，来自可伪造的请求头；非 Web 调用时为空',
    request_method VARCHAR(16) COMMENT 'HTTP 方法；非 Web 调用时为空',
    request_uri    VARCHAR(1000) COMMENT '请求路径；非 Web 调用时为空',
    trace_id       VARCHAR(128) COMMENT '链路 id，用于查应用日志',
    changes        MEDIUMTEXT   NOT NULL COMMENT '字段变更，JSON 数组，元素含 field、label、oldValue、newValue；没有变更为 []'
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '操作日志';
CREATE INDEX idx_operation_log_biz ON sys_operation_log (module, biz_id, occurred_at);
CREATE INDEX idx_operation_log_operator ON sys_operation_log (operator_id, occurred_at);
