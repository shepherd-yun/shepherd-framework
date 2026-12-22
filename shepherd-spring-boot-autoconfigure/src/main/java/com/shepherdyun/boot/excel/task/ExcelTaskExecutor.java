package com.shepherdyun.boot.excel.task;

import com.shepherdyun.boot.excel.ShepherdExcelProperties;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.core.task.TaskDecorator;
import org.springframework.scheduling.concurrent.CustomizableThreadFactory;

import java.time.Duration;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 导入导出专用线程池：固定并发 + 有界队列，满了就抛 {@link RejectedExecutionException}。
 *
 * <p><b>刻意不实现 {@link java.util.concurrent.Executor}</b>：Boot 的 applicationTaskExecutor 挂着
 * {@code @ConditionalOnMissingBean(Executor.class)}，这里一旦是 Executor 类型的 Bean，
 * 下游所有 @Async 的默认线程池就会静默消失。
 */
public class ExcelTaskExecutor implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(ExcelTaskExecutor.class);

    private final int concurrency;
    private final int queueCapacity;
    private final Duration shutdownTimeout;
    private final @Nullable TaskDecorator decorator;

    private volatile ThreadPoolExecutor pool;

    public ExcelTaskExecutor(ShepherdExcelProperties.Task properties, @Nullable TaskDecorator decorator) {
        this.concurrency = properties.getConcurrency();
        this.queueCapacity = properties.getQueueCapacity();
        this.shutdownTimeout = properties.getShutdownTimeout();
        this.decorator = decorator;
        // 构造时就建好，业务在 @PostConstruct 里提交任务也能用
        this.pool = createPool();
    }

    private ThreadPoolExecutor createPool() {
        BlockingQueue<Runnable> queue = queueCapacity > 0
                ? new LinkedBlockingQueue<>(queueCapacity) : new SynchronousQueue<>();
        CustomizableThreadFactory threads = new CustomizableThreadFactory("shepherd-excel-");
        // 停机等待由 stop() 负责，超时后不再拖住 JVM 退出
        threads.setDaemon(true);
        ThreadPoolExecutor created = new ThreadPoolExecutor(
                concurrency, concurrency, 60, TimeUnit.SECONDS, queue, threads);
        created.allowCoreThreadTimeOut(true);
        return created;
    }

    /** @throws RejectedExecutionException 队列已满或正在停机 */
    public void execute(Runnable task) {
        pool.execute(decorator == null ? task : decorator.decorate(task));
    }

    @Override
    public synchronized void start() {
        if (pool.isShutdown()) {
            pool = createPool();
        }
    }

    /**
     * 放弃排队任务，等执行中的收尾。
     *
     * <p>排队的导入不趁停机窗口开跑：很可能跑到一半被杀，留下半截数据；没开始则一行未写，可放心重交。
     */
    @Override
    public synchronized void stop() {
        ThreadPoolExecutor stopping = pool;
        int dropped = stopping.getQueue().size();
        stopping.getQueue().clear();
        stopping.shutdown();
        if (dropped > 0) {
            log.warn("停机，放弃 {} 个排队中的 Excel 任务", dropped);
        }
        try {
            if (!stopping.awaitTermination(shutdownTimeout.toMillis(), TimeUnit.MILLISECONDS)) {
                log.warn("停机等待 {} 后仍有 {} 个 Excel 任务未完成", shutdownTimeout, stopping.getActiveCount());
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public boolean isRunning() {
        return !pool.isShutdown();
    }

    /**
     * 停机时大的先停：要晚于 web 服务器（请求停了才不会再有新提交），
     * 早于默认 phase 为 0 的 Redis 连接（收尾的任务还要写最终状态）。
     */
    @Override
    public int getPhase() {
        return SmartLifecycle.DEFAULT_PHASE / 2;
    }
}
