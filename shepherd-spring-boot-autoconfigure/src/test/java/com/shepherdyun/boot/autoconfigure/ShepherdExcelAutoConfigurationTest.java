package com.shepherdyun.boot.autoconfigure;

import org.apache.fesod.sheet.annotation.ExcelProperty;
import com.shepherdyun.boot.excel.ExcelImporter;
import com.shepherdyun.boot.excel.ExcelTemplateOptions;
import com.shepherdyun.boot.excel.ExcelTemplateWriter;
import com.shepherdyun.boot.excel.task.AsyncExcelService;
import com.shepherdyun.boot.excel.task.ExcelTask;
import com.shepherdyun.boot.excel.task.ExcelTaskController;
import com.shepherdyun.boot.excel.task.ExcelTaskExecutor;
import com.shepherdyun.boot.excel.task.ExcelTaskStore;
import com.shepherdyun.boot.excel.task.RedisExcelTaskStore;
import com.shepherdyun.boot.serialno.SerialNoGenerator;
import com.shepherdyun.boot.storage.ObjectStorage;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class ShepherdExcelAutoConfigurationTest {

    @Configuration(proxyBeanMethods = false)
    static class AsyncDepsPresent {
        @Bean StringRedisTemplate stringRedisTemplate() { return mock(StringRedisTemplate.class); }
        @Bean ObjectStorage objectStorage() { return mock(ObjectStorage.class); }
        @Bean SerialNoGenerator serialNoGenerator() { return mock(SerialNoGenerator.class); }
        @Bean JsonMapper jsonMapper() { return JsonMapper.builder().build(); }
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomStorePresent {
        @Bean StringRedisTemplate stringRedisTemplate() { return mock(StringRedisTemplate.class); }
        @Bean ObjectStorage objectStorage() { return mock(ObjectStorage.class); }
        @Bean SerialNoGenerator serialNoGenerator() { return mock(SerialNoGenerator.class); }
        @Bean JsonMapper jsonMapper() { return JsonMapper.builder().build(); }

        @Bean
        ExcelTaskStore customStore() {
            return new ExcelTaskStore() {
                @Override public void save(ExcelTask task) { }
                @Override public Optional<ExcelTask> find(String id) { return Optional.empty(); }
            };
        }
    }

    /** Redis 在位（= 打算用异步）但没有对象存储承载结果文件。 */
    @Configuration(proxyBeanMethods = false)
    static class StorageMissing {
        @Bean StringRedisTemplate stringRedisTemplate() { return mock(StringRedisTemplate.class); }
        @Bean SerialNoGenerator serialNoGenerator() { return mock(SerialNoGenerator.class); }
        @Bean JsonMapper jsonMapper() { return JsonMapper.builder().build(); }
    }

    @Configuration(proxyBeanMethods = false)
    static class SerialNoMissing {
        @Bean StringRedisTemplate stringRedisTemplate() { return mock(StringRedisTemplate.class); }
        @Bean ObjectStorage objectStorage() { return mock(ObjectStorage.class); }
        @Bean JsonMapper jsonMapper() { return JsonMapper.builder().build(); }
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ShepherdExcelAutoConfiguration.class));

    @Test
    void nothing_is_wired_when_disabled() {
        runner.run(context -> assertThat(context).doesNotHaveBean(ExcelImporter.class));
    }

    @Test
    void sync_import_works_without_redis_storage_or_security() {
        runner.withPropertyValues("shepherd.excel.enabled=true")
                .run(context -> {
                    assertThat(context).hasSingleBean(ExcelImporter.class);
                    assertThat(context).doesNotHaveBean(AsyncExcelService.class);
                });
    }

    static class TemplateRow {
        @ExcelProperty("部门") private String deptName;
    }

    /** 静态的 ExcelResponses 读不到配置，template.* 必须经由这个 Bean 才生效。 */
    @Test
    void template_writer_honours_the_configured_rows_and_hidden_sheet_name() {
        runner.withPropertyValues("shepherd.excel.enabled=true",
                        "shepherd.excel.template.default-rows=20",
                        "shepherd.excel.template.hidden-sheet-name=dict")
                .run(context -> {
                    var response = new MockHttpServletResponse();
                    // 选项含逗号，会落到隐藏 sheet
                    context.getBean(ExcelTemplateWriter.class).write(response, "模板.xlsx", TemplateRow.class,
                            ExcelTemplateOptions.builder().dropdown("deptName", List.of("北京,朝阳", "上海")).build());

                    try (var wb = new XSSFWorkbook(new ByteArrayInputStream(response.getContentAsByteArray()))) {
                        var regions = wb.getSheetAt(0).getDataValidations().get(0)
                                .getRegions().getCellRangeAddresses();
                        assertThat(regions[0].getLastRow()).isEqualTo(20);
                        assertThat(wb.getSheet("dict")).isNotNull();
                    }
                });
    }

    /** 签名里有 HttpServletResponse，非 servlet 应用（如批处理）只用导入时不能被它拖垮。 */
    @Test
    void template_writer_stands_down_without_the_servlet_api() {
        runner.withPropertyValues("shepherd.excel.enabled=true")
                .withClassLoader(new FilteredClassLoader(HttpServletResponse.class))
                .run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(ExcelImporter.class);
                    assertThat(context).doesNotHaveBean("excelTemplateWriter");
                });
    }

    @Test
    void async_beans_are_wired_when_every_dependency_is_present() {
        runner.withPropertyValues("shepherd.excel.enabled=true")
                .withUserConfiguration(AsyncDepsPresent.class)
                .run(context -> {
                    assertThat(context).hasSingleBean(AsyncExcelService.class);
                    assertThat(context).hasSingleBean(ExcelTaskController.class);
                    assertThat(context.getBean(ExcelTaskStore.class))
                            .isInstanceOf(RedisExcelTaskStore.class);
                });
    }

    @Test
    void a_downstream_task_store_replaces_the_redis_default() {
        runner.withPropertyValues("shepherd.excel.enabled=true")
                .withUserConfiguration(CustomStorePresent.class)
                .run(context -> {
                    assertThat(context).hasSingleBean(ExcelTaskStore.class);
                    assertThat(context.getBean(ExcelTaskStore.class))
                            .isNotInstanceOf(RedisExcelTaskStore.class);
                });
    }

    @Test
    void the_task_endpoint_can_be_turned_off() {
        runner.withPropertyValues("shepherd.excel.enabled=true",
                        "shepherd.excel.task.endpoint-enabled=false")
                .withUserConfiguration(AsyncDepsPresent.class)
                .run(context -> {
                    assertThat(context).hasSingleBean(AsyncExcelService.class);
                    assertThat(context).doesNotHaveBean(ExcelTaskController.class);
                });
    }

    /** 缺依赖要在启动时说清楚缺什么，而不是留到运行时静默失效。 */
    @Test
    void missing_object_storage_fails_fast_and_says_what_is_missing() {
        runner.withPropertyValues("shepherd.excel.enabled=true")
                .withUserConfiguration(StorageMissing.class)
                .run(context -> assertThat(context).getFailure()
                        .hasStackTraceContaining("shepherd.storage"));
    }

    @Test
    void missing_serial_no_generator_fails_fast_and_says_what_is_missing() {
        runner.withPropertyValues("shepherd.excel.enabled=true")
                .withUserConfiguration(SerialNoMissing.class)
                .run(context -> assertThat(context).getFailure()
                        .hasStackTraceContaining("SerialNoGenerator"));
    }

    /** 专用线程池若是 Executor 类型的 Bean，Boot 会让位，下游 @Async 的默认线程池就没了。 */
    @Test
    void the_dedicated_pool_does_not_displace_boots_task_executor() {
        runner.withPropertyValues("shepherd.excel.enabled=true")
                .withConfiguration(AutoConfigurations.of(TaskExecutionAutoConfiguration.class))
                .withUserConfiguration(AsyncDepsPresent.class)
                .run(context -> {
                    assertThat(context).hasSingleBean(ExcelTaskExecutor.class);
                    assertThat(context).hasBean("applicationTaskExecutor");
                });
    }
}
