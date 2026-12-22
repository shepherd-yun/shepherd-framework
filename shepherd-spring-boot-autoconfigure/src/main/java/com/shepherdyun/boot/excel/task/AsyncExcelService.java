package com.shepherdyun.boot.excel.task;

import org.apache.fesod.sheet.ExcelWriter;
import org.apache.fesod.sheet.FesodSheet;
import org.apache.fesod.sheet.write.metadata.WriteSheet;
import com.shepherdyun.boot.excel.ExcelErrorCode;
import com.shepherdyun.boot.excel.ExcelException;
import com.shepherdyun.boot.excel.ExcelImportObserver;
import com.shepherdyun.boot.excel.ExcelImportResult;
import com.shepherdyun.boot.excel.ExcelImporter;
import com.shepherdyun.boot.excel.ExcelRowError;
import com.shepherdyun.boot.excel.ShepherdExcelProperties;
import com.shepherdyun.boot.serialno.SerialNoGenerator;
import com.shepherdyun.boot.serialno.SerialNoRule;
import com.shepherdyun.boot.storage.ObjectStorage;
import org.apache.fesod.sheet.support.ExcelTypeEnum;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

/**
 * 异步导入导出编排。
 *
 * <p>执行提交给注入的 {@link Executor}——装配时给的是专用的 {@link ExcelTaskExecutor}，
 * 其上挂着既有的 MdcTaskDecorator，因此异步任务的日志带得上 traceId。
 *
 * <p>刻意不用 {@code @Async} 注解：本类提交任务的入口（submitExport / submitImport）与执行方法
 * 在同一个类里，同类内部直调不走代理，{@code @Async} 会静默失效、整个导出在请求线程上同步跑完。
 */
public class AsyncExcelService implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(AsyncExcelService.class);
    private static final String XLSX_CONTENT_TYPE =
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    private static final SerialNoRule TASK_NO = SerialNoRule.builder()
            .prefix("EX").datePattern("yyyyMMdd").seqLength(4).build();

    private final ExcelTaskStore store;
    private final ObjectStorage storage;
    private final SerialNoGenerator serialNo;
    private final ExcelImporter importer;
    private final ShepherdExcelProperties properties;
    private final Executor executor;
    private final ExcelTaskHeartbeat heartbeat;

    public AsyncExcelService(ExcelTaskStore store, ObjectStorage storage, SerialNoGenerator serialNo,
                             ExcelImporter importer, ShepherdExcelProperties properties,
                             Executor executor) {
        this.store = store;
        this.storage = storage;
        this.serialNo = serialNo;
        this.importer = importer;
        this.properties = properties;
        this.executor = executor;
        this.heartbeat = new ExcelTaskHeartbeat(store, properties.getTask().getHeartbeatTimeout());
    }

    public <T> String submitExport(ExcelExportRequest<T> request, String ownerId) {
        String taskId = serialNo.next(TASK_NO);
        submit(ExcelTask.pending(taskId, ExcelTaskType.EXPORT, ownerId, request.fileName()),
                () -> runExport(taskId, request));
        return taskId;
    }

    public <T> String submitImport(MultipartFile file, Class<T> head,
                                   Consumer<List<T>> consumer, String ownerId) {
        String fileName = file.getOriginalFilename() == null ? "import.xlsx" : file.getOriginalFilename();
        // 必须在返回前转存：请求结束后 MultipartFile 的临时文件会被清理，异步线程再读就是空的。
        // 存磁盘而不是 byte[]：排队的任务也占着这份内容，放堆里几个大文件就能撑爆内存
        Path upload = saveUpload(file);
        try {
            String taskId = serialNo.next(TASK_NO);
            submit(ExcelTask.pending(taskId, ExcelTaskType.IMPORT, ownerId, fileName), () -> {
                try {
                    runImport(taskId, upload, head, consumer);
                } finally {
                    delete(upload);
                }
            });
            return taskId;
        } catch (RuntimeException ex) {
            delete(upload);
            throw ex;
        }
    }

    private void submit(ExcelTask task, Runnable work) {
        store.save(task);
        heartbeat.begin(task.id());
        try {
            executor.execute(() -> {
                try {
                    work.run();
                } finally {
                    heartbeat.end(task.id());
                }
            });
        } catch (RejectedExecutionException ex) {
            heartbeat.end(task.id());
            store.save(task.failed(ExcelErrorCode.TOO_MANY_TASKS.getMessage()));
            throw new ExcelException(ExcelErrorCode.TOO_MANY_TASKS,
                    ExcelErrorCode.TOO_MANY_TASKS.getMessage(), ex);
        }
    }

    private <T> void runExport(String taskId, ExcelExportRequest<T> request) {
        Path file = null;
        try {
            reportProgress(taskId, 0);
            file = createTempFile();
            long processed = 0;
            ExcelWriter writer = FesodSheet.write(file.toFile(), request.head())
                    .excelType(ExcelTypeEnum.XLSX).build();
            try {
                WriteSheet sheet = FesodSheet.writerSheet("Sheet1").build();
                for (int pageNo = 1; ; pageNo++) {
                    List<T> page = request.pageFetcher().apply(pageNo);
                    if (page == null || page.isEmpty()) {
                        break;
                    }
                    writer.write(page, sheet);
                    processed += page.size();
                    reportProgress(taskId, processed);
                }
            } finally {
                writer.finish();
            }

            String key = properties.getExportKeyPrefix() + taskId + ".xlsx";
            storage.put(key, file, XLSX_CONTENT_TYPE);
            long done = processed;
            store.find(taskId).ifPresent(t -> store.save(t.withProgress(done, done).succeeded(key)));
        } catch (Throwable ex) {
            fail(taskId, "导出失败：", ex);
        } finally {
            delete(file);
        }
    }

    private <T> void runImport(String taskId, Path upload, Class<T> head, Consumer<List<T>> consumer) {
        Path errorFile = null;
        try {
            reportProgress(taskId, 0);
            // 错误文件必须用观察者给的全量错误：result.errors() 已按 inline-error-limit 截断
            List<ExcelRowError> errors = new ArrayList<>();
            ExcelImportResult<T> result = importer.read(upload, head, consumer,
                    new ExcelImportObserver() {
                        @Override
                        public void onProgress(long processed) {
                            reportProgress(taskId, processed);
                        }

                        @Override
                        public void onErrors(List<ExcelRowError> allErrors) {
                            errors.addAll(allErrors);
                        }
                    });
            String errorKey = null;
            if (!errors.isEmpty()) {
                errorKey = properties.getErrorKeyPrefix() + taskId + ".xlsx";
                errorFile = createTempFile();
                FesodSheet.write(errorFile.toFile(), ExcelErrorRow.class).excelType(ExcelTypeEnum.XLSX)
                        .sheet("错误行").doWrite(errors.stream().map(ExcelErrorRow::new).toList());
                storage.put(errorKey, errorFile, XLSX_CONTENT_TYPE);
            }
            String key = errorKey;
            store.find(taskId).ifPresent(t -> store.save(
                    t.withProgress(result.total(), result.total()).succeeded(key)));
        } catch (Throwable ex) {
            fail(taskId, "导入失败：", ex);
        } finally {
            delete(errorFile);
        }
    }

    /** 连 Error 一起接：OOM 时若不落 FAILED，前端会一直轮询一个不会再动的任务。 */
    private void fail(String taskId, String prefix, Throwable ex) {
        log.warn("Excel 任务 {} 失败", taskId, ex);
        store.find(taskId).ifPresent(t -> store.save(t.failed(prefix + ex.getMessage())));
    }

    private static Path createTempFile() throws IOException {
        return Files.createTempFile("shepherd-excel-", ".tmp");
    }

    private static Path saveUpload(MultipartFile upload) {
        Path file = null;
        try (InputStream in = upload.getInputStream()) {
            file = createTempFile();
            Files.copy(in, file, StandardCopyOption.REPLACE_EXISTING);
            return file;
        } catch (IOException ex) {
            delete(file);
            throw new ExcelException(ExcelErrorCode.PARSE_FAILED, "读取上传文件失败", ex);
        }
    }

    private static void delete(@Nullable Path file) {
        if (file == null) {
            return;
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException ex) {
            log.warn("Excel 临时文件 {} 删除失败", file, ex);
        }
    }

    /** 进度只供展示，写失败不能中断任务——导入此前的批次已经提交，中断会留下导了一半的数据。 */
    private void reportProgress(String taskId, long processed) {
        try {
            store.find(taskId).ifPresent(t -> store.save(t.withProgress(processed, -1)));
        } catch (Exception ex) {
            log.warn("Excel 任务 {} 更新进度失败，任务继续", taskId, ex);
        }
    }

    public Optional<ExcelTaskVo> findForOwner(String taskId, String ownerId) {
        return store.find(taskId)
                // 归属不匹配与不存在返回同一结果——403 会确认「该 id 存在但不属于你」
                .filter(task -> task.ownerId().equals(ownerId))
                .map(this::detectInterruption)
                .map(task -> ExcelTaskVo.from(task,
                        task.resultKey() == null ? null : storage.publicUrl(task.resultKey())));
    }

    /**
     * 执行实例重启或宕机后没人再更新任务，靠心跳过期认出来。
     *
     * <p>只改返回值、不写回存储：心跳也可能因 Redis 抖动而误断，任务其实还在跑，
     * 写回会与它的最终状态互相覆盖；不写回则心跳恢复后查询自动回到真实状态。
     */
    private ExcelTask detectInterruption(ExcelTask task) {
        if (task.finished() || store.isAlive(task.id())) {
            return task;
        }
        // 读任务与查心跳之间任务可能刚好结束，再读一次以免把成功误报成中断
        ExcelTask latest = store.find(task.id()).orElse(task);
        if (latest.finished()) {
            return latest;
        }
        boolean partlyImported = latest.type() == ExcelTaskType.IMPORT
                && latest.status() == ExcelTaskStatus.RUNNING;
        return latest.failed(partlyImported
                ? "任务已中断（服务重启或异常退出），部分数据可能已入库，请核对后再重新导入"
                : "任务已中断（服务重启或异常退出），请重新提交");
    }

    @Override
    public void destroy() {
        heartbeat.close();
    }
}
