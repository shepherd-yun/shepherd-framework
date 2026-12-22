package com.shepherdyun.boot.excel.task;

import org.apache.fesod.sheet.annotation.ExcelProperty;
import com.shepherdyun.boot.excel.ExcelErrorCode;
import com.shepherdyun.boot.excel.ExcelException;
import com.shepherdyun.boot.excel.ExcelImporter;
import com.shepherdyun.boot.excel.ShepherdExcelProperties;
import com.shepherdyun.boot.serialno.SerialNoGenerator;
import com.shepherdyun.boot.serialno.SerialNoRule;
import com.shepherdyun.boot.storage.ObjectRef;
import com.shepherdyun.boot.storage.ObjectStorage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AsyncExcelServiceTest {

    public static class Row {
        @ExcelProperty("姓名") private String name;

        public Row() {
        }

        public Row(String name) {
            this.name = name;
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }
    }

    /** 内存版 store，比 mock 更直白——本测试要断言的是任务状态流转，不是调用次数。 */
    static class InMemoryStore implements ExcelTaskStore {
        final Map<String, ExcelTask> saved = new HashMap<>();
        final List<ExcelTaskStatus> statusTrail = new ArrayList<>();
        boolean failOnProgress;
        boolean alive = true;

        @Override
        public void save(ExcelTask task) {
            if (failOnProgress && task.status() == ExcelTaskStatus.RUNNING) {
                throw new IllegalStateException("Redis 超时");
            }
            saved.put(task.id(), task);
            statusTrail.add(task.status());
        }

        @Override
        public Optional<ExcelTask> find(String id) {
            return Optional.ofNullable(saved.get(id));
        }

        @Override
        public boolean isAlive(String id) {
            return alive;
        }
    }

    /** 只记录不执行：submit 的断言要看「刚提交」的状态，执行由测试显式直调 runExport/runImport。 */
    static class DeferredExecutor implements java.util.concurrent.Executor {
        final List<Runnable> queued = new ArrayList<>();

        @Override
        public void execute(Runnable command) {
            queued.add(command);
        }

        void runAll() {
            List<Runnable> pending = List.copyOf(queued);
            queued.clear();
            pending.forEach(Runnable::run);
        }
    }

    private final ShepherdExcelProperties props = new ShepherdExcelProperties();
    private final Map<String, byte[]> uploaded = new HashMap<>();
    private final List<Path> tempFiles = new ArrayList<>();
    private InMemoryStore store;
    private ObjectStorage storage;
    private DeferredExecutor executor;
    private AsyncExcelService service;

    @BeforeEach
    void setUp() {
        store = new InMemoryStore();
        storage = mock(ObjectStorage.class);
        executor = new DeferredExecutor();
        // 上传完临时文件就删了，内容得在调用当时读走
        when(storage.put(anyString(), any(Path.class), anyString())).thenAnswer(inv -> {
            tempFiles.add(inv.getArgument(1));
            uploaded.put(inv.getArgument(0), Files.readAllBytes(inv.getArgument(1)));
            return mock(ObjectRef.class);
        });
        when(storage.publicUrl(anyString()))
                .thenAnswer(inv -> "https://cdn.example.com/" + inv.getArgument(0));

        SerialNoGenerator serialNo = mock(SerialNoGenerator.class);
        when(serialNo.next(any(SerialNoRule.class))).thenReturn("EX202609130001");

        service = new AsyncExcelService(store, storage, serialNo,
                new ExcelImporter(props, null), props, executor);
    }

    private static ExcelExportRequest<Row> request(java.util.function.IntFunction<List<Row>> fetcher) {
        return ExcelExportRequest.<Row>builder()
                .fileName("订单.xlsx").head(Row.class).pageFetcher(fetcher).build();
    }

    @Test
    void submit_export_records_a_pending_task_owned_by_the_submitter() {
        String taskId = service.submitExport(request(pageNo -> List.of()), "alice");

        assertThat(taskId).isEqualTo("EX202609130001");
        ExcelTask task = store.find(taskId).orElseThrow();
        assertThat(task.status()).isEqualTo(ExcelTaskStatus.PENDING);
        assertThat(task.ownerId()).isEqualTo("alice");
        assertThat(task.type()).isEqualTo(ExcelTaskType.EXPORT);
    }

    /** 提交必须把活儿交给 executor，而不是在请求线程上同步跑完。 */
    @Test
    void submit_export_hands_the_work_to_the_executor() {
        service.submitExport(request(pageNo -> List.of()), "alice");

        assertThat(executor.queued).hasSize(1);
    }

    @Test
    void run_export_uploads_the_workbook_and_marks_the_task_succeeded() {
        String taskId = service.submitExport(
                request(pageNo -> pageNo == 1 ? List.of(new Row("张三")) : List.of()), "alice");

        executor.runAll();

        assertThat(uploaded).hasSize(1);
        String key = uploaded.keySet().iterator().next();
        byte[] bytes = uploaded.get(key);

        assertThat(key).startsWith("excel/export/").contains(taskId);
        assertThat(new String(bytes, 0, 2)).as("上传的是 xlsx（zip 魔数 PK）").isEqualTo("PK");

        ExcelTask task = store.find(taskId).orElseThrow();
        assertThat(task.status()).isEqualTo(ExcelTaskStatus.SUCCEEDED);
        assertThat(task.resultKey()).isEqualTo(key);
        assertThat(store.statusTrail).containsSubsequence(
                ExcelTaskStatus.PENDING, ExcelTaskStatus.SUCCEEDED);
    }

    @Test
    void run_export_marks_the_task_failed_when_the_fetcher_blows_up() {
        String taskId = service.submitExport(request(pageNo -> {
            throw new IllegalStateException("查库炸了");
        }), "alice");

        executor.runAll();

        ExcelTask task = store.find(taskId).orElseThrow();
        assertThat(task.status()).isEqualTo(ExcelTaskStatus.FAILED);
        assertThat(task.errorMessage()).contains("查库炸了");
    }

    @Test
    void find_for_owner_hides_other_peoples_tasks() {
        String taskId = service.submitExport(request(pageNo -> List.of()), "alice");

        assertThat(service.findForOwner(taskId, "alice")).isPresent();
        // 归属不匹配与不存在给同一个结果——403 等于确认「该 id 存在但不属于你」
        assertThat(service.findForOwner(taskId, "bob")).isEmpty();
        assertThat(service.findForOwner("EX-nope", "alice")).isEmpty();
    }

    @Test
    void vo_carries_a_download_url_instead_of_the_raw_object_key() {
        String taskId = service.submitExport(
                request(pageNo -> pageNo == 1 ? List.of(new Row("张三")) : List.of()), "alice");
        executor.runAll();

        ExcelTaskVo vo = service.findForOwner(taskId, "alice").orElseThrow();

        assertThat(vo.downloadUrl()).startsWith("https://cdn.example.com/excel/export/");
        assertThat(vo.status()).isEqualTo("SUCCEEDED");
    }

    /** 请求结束后 MultipartFile 的临时文件就没了，内容必须在 submit 返回前读出来。 */
    @Test
    void submit_import_reads_the_upload_before_returning() {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        org.apache.fesod.sheet.FesodSheet.write(out, Row.class).sheet("Sheet1").doWrite(List.of(new Row("张三")));
        var file = new MockMultipartFile("file", "users.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", out.toByteArray());

        List<Row> consumed = new ArrayList<>();
        String taskId = service.submitImport(file, Row.class, consumed::addAll, "alice");

        // 提交后把上传流清空，模拟请求结束——异步执行仍应拿到内容
        executor.runAll();

        assertThat(consumed).extracting(Row::getName).containsExactly("张三");
        ExcelTask task = store.find(taskId).orElseThrow();
        assertThat(task.type()).isEqualTo(ExcelTaskType.IMPORT);
        assertThat(task.status()).isEqualTo(ExcelTaskStatus.SUCCEEDED);
        assertThat(task.resultKey()).as("无错误行时不产出错误文件").isNull();
    }

    /** 有错误行时把它们写成 Excel 落对象存储，形成「改完重传」的闭环。 */
    @Test
    void failed_rows_are_written_back_as_an_error_workbook() throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        org.apache.fesod.sheet.FesodSheet.write(out, Row.class).sheet("Sheet1")
                .doWrite(List.of(new Row("张三"), new Row("李四")));
        var file = new MockMultipartFile("file", "users.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", out.toByteArray());

        String taskId = service.submitImport(file, Row.class, batch -> {
            throw new IllegalStateException("写库唯一键冲突");
        }, "alice");
        executor.runAll();

        assertThat(uploaded).hasSize(1);
        String key = uploaded.keySet().iterator().next();
        byte[] bytes = uploaded.get(key);
        assertThat(key).startsWith("excel/error/").contains(taskId);

        var wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(
                new java.io.ByteArrayInputStream(bytes));
        assertThat(wb.getSheetAt(0).getRow(0).getCell(0).getStringCellValue()).isEqualTo("行号");
        assertThat(wb.getSheetAt(0).getLastRowNum()).as("表头 + 2 条错误行").isEqualTo(2);
        assertThat(wb.getSheetAt(0).getRow(1).getCell(2).getStringCellValue())
                .contains("写库唯一键冲突");

        assertThat(store.find(taskId).orElseThrow().resultKey()).isEqualTo(key);
    }

    private static MockMultipartFile upload(int rows) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        org.apache.fesod.sheet.FesodSheet.write(out, Row.class).sheet("Sheet1").doWrite(
                java.util.stream.IntStream.range(0, rows).mapToObj(i -> new Row("用户" + i)).toList());
        return new MockMultipartFile("file", "users.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", out.toByteArray());
    }

    /** inline-error-limit 只约束接口返回体；错误文件被截断的话，用户改完重传仍会漏掉后面的错误行。 */
    @Test
    void the_error_workbook_keeps_every_error_beyond_the_inline_limit() throws Exception {
        props.setInlineErrorLimit(2);

        service.submitImport(upload(5), Row.class, batch -> {
            throw new IllegalStateException("写库唯一键冲突");
        }, "alice");
        executor.runAll();

        byte[] bytes = uploaded.values().iterator().next();
        try (var wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(
                new java.io.ByteArrayInputStream(bytes))) {
            assertThat(wb.getSheetAt(0).getLastRowNum()).as("表头 + 5 条错误行").isEqualTo(5);
        }
    }

    @Test
    void a_running_import_reports_its_progress() {
        props.setBatchSize(2);
        List<ExcelTask> seen = new ArrayList<>();

        String taskId = service.submitImport(upload(5), Row.class,
                batch -> seen.add(store.find("EX202609130001").orElseThrow()), "alice");
        executor.runAll();

        assertThat(seen).extracting(ExcelTask::status).containsOnly(ExcelTaskStatus.RUNNING);
        assertThat(seen).as("每批入库时能看到此前各批的进度")
                .extracting(ExcelTask::processed).containsExactly(0L, 2L, 4L);
        assertThat(seen).as("流式解析，读完才知道总数").extracting(ExcelTask::total).containsOnly(-1L);

        ExcelTask done = store.find(taskId).orElseThrow();
        assertThat(done.processed()).isEqualTo(5);
        assertThat(done.total()).isEqualTo(5);
    }

    /** 进度只是展示用：Redis 抖一下就中断的话，会留下已入库一半的数据。 */
    @Test
    void a_failing_progress_update_does_not_abort_the_import() {
        props.setBatchSize(2);
        store.failOnProgress = true;
        List<Row> consumed = new ArrayList<>();

        String taskId = service.submitImport(upload(5), Row.class, consumed::addAll, "alice");
        executor.runAll();

        assertThat(consumed).hasSize(5);
        assertThat(store.find(taskId).orElseThrow().status()).isEqualTo(ExcelTaskStatus.SUCCEEDED);
    }

    @Test
    void temp_files_are_removed_once_the_task_ends() {
        service.submitExport(request(pageNo -> pageNo == 1 ? List.of(new Row("张三")) : List.of()), "alice");
        executor.runAll();

        assertThat(tempFiles).hasSize(1).allSatisfy(file -> assertThat(file).doesNotExist());
    }

    /** 队列满时要让用户当场知道，任务也不能停在 PENDING 上让前端一直轮询。 */
    @Test
    void a_rejected_submission_fails_loudly_and_closes_the_task() {
        SerialNoGenerator serialNo = mock(SerialNoGenerator.class);
        when(serialNo.next(any(SerialNoRule.class))).thenReturn("EX1");
        AsyncExcelService full = new AsyncExcelService(store, storage, serialNo,
                new ExcelImporter(props, null), props, task -> {
            throw new java.util.concurrent.RejectedExecutionException("满了");
        });

        assertThatThrownBy(() -> full.submitImport(upload(1), Row.class, b -> { }, "alice"))
                .isInstanceOf(ExcelException.class)
                .hasFieldOrPropertyWithValue("errorCode", ExcelErrorCode.TOO_MANY_TASKS);
        assertThat(store.find("EX1").orElseThrow().status()).isEqualTo(ExcelTaskStatus.FAILED);
    }

    @Test
    void an_error_such_as_oom_still_closes_the_task() {
        String taskId = service.submitExport(request(pageNo -> {
            throw new OutOfMemoryError("Java heap space");
        }), "alice");
        executor.runAll();

        assertThat(store.find(taskId).orElseThrow().status()).isEqualTo(ExcelTaskStatus.FAILED);
    }

    /** 实例重启后没人再更新任务。只改查询结果：心跳若是误断，恢复后要能回到真实状态。 */
    @Test
    void a_task_without_heartbeat_is_reported_as_interrupted_but_not_overwritten() {
        String taskId = service.submitExport(request(pageNo -> List.of()), "alice");
        store.alive = false;

        ExcelTaskVo vo = service.findForOwner(taskId, "alice").orElseThrow();
        assertThat(vo.status()).isEqualTo("FAILED");
        assertThat(vo.errorMessage()).contains("任务已中断");
        assertThat(store.find(taskId).orElseThrow().status()).isEqualTo(ExcelTaskStatus.PENDING);

        store.alive = true;
        assertThat(service.findForOwner(taskId, "alice").orElseThrow().status()).isEqualTo("PENDING");
    }

    @Test
    void an_interrupted_running_import_warns_about_partly_written_data() {
        store.save(ExcelTask.pending("EX1", ExcelTaskType.IMPORT, "alice", "a.xlsx").withProgress(500, -1));
        store.alive = false;

        assertThat(service.findForOwner("EX1", "alice").orElseThrow().errorMessage()).contains("部分数据可能已入库");
    }

    @Test
    void a_finished_task_needs_no_heartbeat() {
        String taskId = service.submitExport(request(pageNo -> List.of()), "alice");
        executor.runAll();
        store.alive = false;

        assertThat(service.findForOwner(taskId, "alice").orElseThrow().status()).isEqualTo("SUCCEEDED");
    }

    /** 排队期间没有进度更新，心跳必须自己续，否则排久了会被误判成中断。 */
    @Test
    void heartbeat_is_renewed_until_the_task_ends() throws Exception {
        var beats = new java.util.concurrent.ConcurrentLinkedQueue<String>();
        ExcelTaskStore counting = new InMemoryStore() {
            @Override
            public void heartbeat(String id, Duration ttl) {
                beats.add(id);
                throw new IllegalStateException("Redis 抖动不能让后续续期停掉");
            }
        };
        try (ExcelTaskHeartbeat heartbeat = new ExcelTaskHeartbeat(counting, Duration.ofMillis(30))) {
            heartbeat.begin("EX1");
            long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
            while (beats.size() < 3 && System.nanoTime() < deadline) {
                Thread.sleep(5);
            }
            assertThat(beats).hasSizeGreaterThanOrEqualTo(3);

            heartbeat.end("EX1");
            Thread.sleep(50);
            int settled = beats.size();
            Thread.sleep(100);
            assertThat(beats).hasSize(settled);
        }
    }
}
