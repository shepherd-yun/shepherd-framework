package com.shepherdyun.boot.excel.task;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 替本实例上排队与执行中的任务定时续心跳。
 *
 * <p>用独立线程而不是搭进度更新的便车：排队时没有进度，单页查询或单批入库也可能慢过有效期。
 */
class ExcelTaskHeartbeat implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(ExcelTaskHeartbeat.class);

    private final ExcelTaskStore store;
    private final Duration timeout;
    private final Set<String> taskIds = ConcurrentHashMap.newKeySet();
    private final ScheduledExecutorService scheduler;

    ExcelTaskHeartbeat(ExcelTaskStore store, Duration timeout) {
        this.store = store;
        this.timeout = timeout;
        this.scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "shepherd-excel-heartbeat");
            thread.setDaemon(true);
            return thread;
        });
        // 有效期内续三次，偶尔丢一次不至于误判
        long period = Math.max(1, timeout.toMillis() / 3);
        scheduler.scheduleWithFixedDelay(() -> taskIds.forEach(this::beat), period, period, TimeUnit.MILLISECONDS);
    }

    void begin(String taskId) {
        taskIds.add(taskId);
        beat(taskId);
    }

    void end(String taskId) {
        taskIds.remove(taskId);
    }

    /** 异常必须吞掉：抛出去会让 scheduleWithFixedDelay 停止后续所有调度。 */
    private void beat(String taskId) {
        try {
            store.heartbeat(taskId, timeout);
        } catch (Exception ex) {
            log.warn("Excel 任务 {} 续心跳失败，稍后重试", taskId, ex);
        }
    }

    @Override
    public void close() {
        scheduler.shutdownNow();
    }
}
