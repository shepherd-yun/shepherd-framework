package com.shepherdyun.boot.excel;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@Getter
@Setter
@ConfigurationProperties(prefix = "shepherd.excel")
public class ShepherdExcelProperties {

    /** 显式开启才装配——会拖进 POI + xmlbeans 约 18 个 jar。 */
    private boolean enabled = false;

    /** 导入行数硬上限，超出抛 41301。 */
    private int maxRows = 100_000;

    /** 分批回调大小。 */
    private int batchSize = 500;

    /**
     * 仅作建议值暴露给业务方判断走同步还是异步，Starter 自身不据此改变行为——
     * 自动分叉会让同一接口有时返回 xlsx 流、有时返回 JSON。
     */
    private int asyncThresholdRows = 5_000;

    /** 导入结果里 errors 的条数上限，超过则截断；异步导入的错误文件不受此限，始终是全量。 */
    private int inlineErrorLimit = 200;

    private String exportKeyPrefix = "excel/export/";

    private String errorKeyPrefix = "excel/error/";

    private Template template = new Template();

    private Task task = new Task();

    @Getter
    @Setter
    public static class Template {
        /** 下拉生效的行数。不对整列加有效性——会明显拖累文件体积与 Excel 打开速度。 */
        private int defaultRows = 500;

        /** 超长 / 含逗号选项的承载 sheet，写入后标记为隐藏。 */
        private String hiddenSheetName = "__options";
    }

    @Getter
    @Setter
    public static class Task {
        /** 导出文件本就是临时产物，TTL 语义吻合。 */
        private Duration ttl = Duration.ofHours(24);

        /** 单实例同时执行的导入导出任务数，不与业务的 @Async 任务共用线程。 */
        private int concurrency = 4;

        /** 排队任务数上限，超出时提交直接抛 42901；0 表示不排队。 */
        private int queueCapacity = 100;

        /** 停机时等待执行中任务收尾的时长；排队中的任务不等，直接放弃。 */
        private Duration shutdownTimeout = Duration.ofSeconds(20);

        /** 任务心跳的有效期。执行实例失联超过它，查询时任务按已中断（FAILED）返回。 */
        private Duration heartbeatTimeout = Duration.ofSeconds(60);

        private boolean endpointEnabled = true;

        private String endpointPath = "/excel/tasks";
    }
}
