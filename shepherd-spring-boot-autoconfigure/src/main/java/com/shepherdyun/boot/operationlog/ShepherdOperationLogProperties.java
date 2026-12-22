package com.shepherdyun.boot.operationlog;

import lombok.Data;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * shepherd.operation-log.* 配置。
 */
@Data
@ConfigurationProperties(prefix = "shepherd.operation-log")
public class ShepherdOperationLogProperties {

    /** 关闭则 @OperationLog 不产生日志，启动时也不再检查是否实现了 OperationLogRecorder。 */
    private boolean enabled = true;

    /**
     * 内置存储。jdbc：写入 sys_operation_log 表，需先执行附带的建表脚本。
     * 不配置则由项目自己实现 OperationLogRecorder；两者都有时以项目的实现为准。
     */
    private @Nullable Store store;

    public enum Store {
        JDBC
    }
}
