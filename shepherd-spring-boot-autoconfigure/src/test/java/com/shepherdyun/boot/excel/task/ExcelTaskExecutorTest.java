package com.shepherdyun.boot.excel.task;

import com.shepherdyun.boot.excel.ShepherdExcelProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ExcelTaskExecutorTest {

    private final CountDownLatch started = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private final ExcelTaskExecutor executor = executor();

    private static ExcelTaskExecutor executor() {
        ShepherdExcelProperties.Task props = new ShepherdExcelProperties.Task();
        props.setConcurrency(1);
        props.setQueueCapacity(1);
        props.setShutdownTimeout(Duration.ofSeconds(5));
        return new ExcelTaskExecutor(props, null);
    }

    @AfterEach
    void tearDown() {
        release.countDown();
        executor.stop();
    }

    private void occupy(Runnable afterRelease) throws InterruptedException {
        executor.execute(() -> {
            started.countDown();
            try {
                release.await();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            afterRelease.run();
        });
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void rejects_once_the_queue_is_full() throws Exception {
        occupy(() -> { });
        executor.execute(() -> { });

        assertThatThrownBy(() -> executor.execute(() -> { })).isInstanceOf(RejectedExecutionException.class);
    }

    /** 排队的导入若趁停机窗口开跑，很可能跑到一半被杀；没开始则一行未写。 */
    @Test
    void stop_waits_for_the_running_task_but_drops_queued_ones() throws Exception {
        AtomicBoolean runningFinished = new AtomicBoolean();
        AtomicBoolean queuedRan = new AtomicBoolean();
        occupy(() -> runningFinished.set(true));
        executor.execute(() -> queuedRan.set(true));

        Thread stopper = new Thread(executor::stop);
        stopper.start();
        while (executor.isRunning()) {
            Thread.sleep(5);
        }
        release.countDown();
        stopper.join(5_000);

        assertThat(runningFinished).isTrue();
        assertThat(queuedRan).isFalse();
    }

    /** Spring 7 的测试上下文缓存会暂停再恢复 Lifecycle Bean。 */
    @Test
    void can_be_started_again_after_a_stop() throws Exception {
        executor.stop();
        executor.start();

        occupy(() -> { });
    }
}
