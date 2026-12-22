package com.shepherdyun.boot.operationlog;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * shepherd.operation-log.* 配置。
 */
@Data
@ConfigurationProperties(prefix = "shepherd.operation-log")
public class ShepherdOperationLogProperties {

    /** 关闭则 @OperationLog 不产生日志，启动时也不再检查是否实现了 OperationLogRecorder。 */
    private boolean enabled = true;
}
