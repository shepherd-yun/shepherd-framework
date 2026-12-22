package com.shepherdyun.boot.excel;

import org.apache.fesod.sheet.FesodSheet;
import org.apache.fesod.sheet.read.listener.ReadListener;
import jakarta.validation.Validator;
import org.jspecify.annotations.Nullable;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 同步导入：预检 → 流式解析 → 逐行校验 → 分批回调入库 → 汇总结果。
 *
 * <p>不提供「整表读成 List」的便捷方法——那是 OOM 诱饵。
 */
public class ExcelImporter {

    private static final Set<String> SUPPORTED = Set.of("xlsx", "xls", "csv");

    private final ShepherdExcelProperties properties;
    private final @Nullable Validator validator;

    public ExcelImporter(ShepherdExcelProperties properties, @Nullable Validator validator) {
        this.properties = properties;
        this.validator = validator;
    }

    public <T> ExcelImportResult<T> read(MultipartFile file, Class<T> head, Consumer<List<T>> consumer) {
        checkExtension(file.getOriginalFilename());
        try (InputStream in = file.getInputStream()) {
            return read(in, head, consumer);
        } catch (ExcelException ex) {
            throw ex;
        } catch (IOException ex) {
            throw new ExcelException(ExcelErrorCode.PARSE_FAILED, "读取上传文件失败", ex);
        }
    }

    public <T> ExcelImportResult<T> read(InputStream in, Class<T> head, Consumer<List<T>> consumer) {
        return read(in, head, consumer, new ExcelImportObserver() { });
    }

    /** 带观察者的重载：需要中间进度或未截断的全部错误时用。 */
    public <T> ExcelImportResult<T> read(InputStream in, Class<T> head, Consumer<List<T>> consumer,
                                         ExcelImportObserver observer) {
        Path file = null;
        try {
            // 后缀不能带 .xlsx 之类：Fesod 遇到认识的后缀就不再按魔数识别，改错后缀的文件会解析失败
            file = Files.createTempFile("shepherd-excel-", ".tmp");
            Files.copy(in, file, StandardCopyOption.REPLACE_EXISTING);
            return read(file, head, consumer, observer);
        } catch (IOException ex) {
            throw new ExcelException(ExcelErrorCode.PARSE_FAILED, "读取上传文件失败", ex);
        } finally {
            if (file != null) {
                file.toFile().delete();
            }
        }
    }

    /**
     * 从本地文件导入。文件会被读两遍：第一遍只检查，第二遍才回调入库。
     *
     * <p>批次是边读边提交的，行数超限或单元格类型不对如果等读到那一行才发现，前面的批次已经入库，
     * 用户按提示改完重传就会重复导入。多花一遍解析时间，换「整份拒绝时一行都没写」。
     */
    public <T> ExcelImportResult<T> read(Path file, Class<T> head, Consumer<List<T>> consumer,
                                         ExcelImportObserver observer) {
        parse(file, head, new PrecheckListener<>(properties.getMaxRows()));

        BatchReadListener<T> listener = new BatchReadListener<>(
                consumer, validator, properties.getBatchSize(), properties.getMaxRows(),
                observer::onProgress);
        parse(file, head, listener);

        if (listener.total() == 0) {
            throw new ExcelException(ExcelErrorCode.EMPTY_FILE, "文件为空或无数据行");
        }
        List<ExcelRowError> errors = listener.errors();
        observer.onErrors(errors);
        return ExcelImportResult.of(listener.total(), listener.succeeded(), errors,
                properties.getInlineErrorLimit(), null);
    }

    private static <T> void parse(Path file, Class<T> head, ReadListener<T> listener) {
        try {
            FesodSheet.read(file.toFile(), head, listener).sheet().doRead();
        } catch (ExcelException ex) {
            throw ex;
        } catch (Exception ex) {
            // Fesod 会把 listener 抛出的异常包一层，拆出来才不会把 41301 降级成 50005
            if (ex.getCause() instanceof ExcelException wrapped) {
                throw wrapped;
            }
            throw new ExcelException(ExcelErrorCode.PARSE_FAILED, "Excel 解析失败", ex);
        }
    }

    private void checkExtension(@Nullable String fileName) {
        if (fileName == null) {
            throw new ExcelException(ExcelErrorCode.UNSUPPORTED_FORMAT, "缺少文件名，无法判断格式");
        }
        int dot = fileName.lastIndexOf('.');
        String ext = dot < 0 ? "" : fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
        if (!SUPPORTED.contains(ext)) {
            throw new ExcelException(ExcelErrorCode.UNSUPPORTED_FORMAT,
                    "不支持的文件格式 '" + ext + "'，仅支持 xlsx / xls / csv");
        }
    }
}
