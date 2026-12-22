package com.shepherdyun.boot.audit;

import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * 一条操作日志。
 *
 * @param bizId         业务对象 id；没写表达式或求值失败时为 null
 * @param operatorId    操作人 id，来自 {@link AuditorProvider}；取不到登录态时为 null
 * @param occurredAt    方法开始执行的时刻
 * @param errorMessage  失败原因：业务异常为其文案，其他异常只有类名，细节凭 traceId 查日志
 * @param clientIp      客户端 IP，来自可伪造的请求头；非 Web 调用时为 null，下面两项同此
 * @param changes       字段变更，没有则为空列表
 */
public record OperationLogRecord(String module, String action, @Nullable String bizId,
                                 @Nullable Long operatorId, Instant occurredAt, Duration duration,
                                 boolean success, @Nullable String errorMessage,
                                 @Nullable String clientIp, @Nullable String requestMethod,
                                 @Nullable String requestUri, @Nullable String traceId,
                                 List<FieldChange> changes) {

    public OperationLogRecord {
        changes = List.copyOf(changes);
    }
}
