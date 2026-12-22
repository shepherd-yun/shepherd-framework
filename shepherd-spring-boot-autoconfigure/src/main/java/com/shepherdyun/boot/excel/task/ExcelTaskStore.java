package com.shepherdyun.boot.excel.task;

import java.time.Duration;
import java.util.Optional;

/**
 * 任务存储 SPI。默认实现是 Redis（见 RedisExcelTaskStore）；
 * 下游需要持久化时声明自己的 Bean 即可覆盖——Starter 不往下游数据库建表。
 */
public interface ExcelTaskStore {

    void save(ExcelTask task);

    Optional<ExcelTask> find(String id);

    /**
     * 声明任务所在实例还活着，{@code ttl} 内有效。
     *
     * <p>独立于 {@link #save} 而不是往 {@link ExcelTask} 里加时间戳：心跳线程与执行线程并发地
     * 「读出、改、写回」同一条记录，会互相覆盖进度乃至最终状态。
     */
    default void heartbeat(String id, Duration ttl) {
    }

    /** 心跳是否仍有效。默认恒为 true：没实现心跳的存储不做中断判定，行为与以前一致。 */
    default boolean isAlive(String id) {
        return true;
    }
}
