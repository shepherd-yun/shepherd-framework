package com.shepherdyun.boot.autoconfigure;

import org.apache.fesod.sheet.FesodSheet;
import com.shepherdyun.boot.excel.ExcelImporter;
import com.shepherdyun.boot.excel.ExcelTemplateWriter;
import com.shepherdyun.boot.excel.ShepherdExcelProperties;
import com.shepherdyun.boot.excel.task.AsyncExcelService;
import com.shepherdyun.boot.excel.task.ExcelTaskController;
import com.shepherdyun.boot.excel.task.ExcelTaskExecutor;
import com.shepherdyun.boot.excel.task.ExcelTaskStore;
import com.shepherdyun.boot.excel.task.RedisExcelTaskStore;
import com.shepherdyun.boot.serialno.SerialNoGenerator;
import com.shepherdyun.boot.storage.ObjectStorage;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Validator;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.TaskDecorator;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.json.JsonMapper;


/**
 * Excel 导入导出装配。
 *
 * <p>默认关闭（{@code shepherd.excel.enabled=false}）：开启会拖进 POI + xmlbeans 约 18 个 jar。
 *
 * <p><b>同步与异步分两层装配</b>：{@link ExcelImporter} 无额外依赖，开启即有；
 * 异步能力以「容器中有 {@link StringRedisTemplate}」为启用信号——任务态存 Redis，
 * 没有 Redis 就谈不上异步。异步一旦启用，缺 {@link ObjectStorage} 或 {@link SerialNoGenerator}
 * 都会在启动时 fail-fast 并指明缺什么，而不是像静默失效那样留到运行时才炸。
 */
@AutoConfiguration
@ConditionalOnClass(FesodSheet.class)
@ConditionalOnProperty(prefix = "shepherd.excel", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(ShepherdExcelProperties.class)
public class ShepherdExcelAutoConfiguration {

    /** 同步导入不依赖 Redis / 存储 / 安全，可独立使用。 */
    @Bean
    @ConditionalOnMissingBean
    public ExcelImporter excelImporter(ShepherdExcelProperties properties,
                                       ObjectProvider<Validator> validator) {
        return new ExcelImporter(properties, validator.getIfAvailable());
    }

    /** 签名依赖 servlet API，非 web 应用只用导入时不装配。 */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnClass(HttpServletResponse.class)
    public ExcelTemplateWriter excelTemplateWriter(ShepherdExcelProperties properties) {
        return new ExcelTemplateWriter(properties);
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({StringRedisTemplate.class, ObjectStorage.class, SecurityContextHolder.class})
    @ConditionalOnBean(StringRedisTemplate.class)
    static class AsyncConfiguration {

        @Bean
        @ConditionalOnMissingBean(ExcelTaskStore.class)
        ExcelTaskStore redisExcelTaskStore(StringRedisTemplate redis,
                                           ShepherdExcelProperties properties,
                                           ObjectProvider<JsonMapper> jsonMapper) {
            return new RedisExcelTaskStore(redis, properties,
                    jsonMapper.getIfAvailable(() -> JsonMapper.builder().build()));
        }

        @Bean
        @ConditionalOnMissingBean
        AsyncExcelService asyncExcelService(ExcelTaskStore store,
                                            ObjectProvider<ObjectStorage> storage,
                                            ObjectProvider<SerialNoGenerator> serialNo,
                                            ExcelImporter importer,
                                            ShepherdExcelProperties properties,
                                            ExcelTaskExecutor taskExecutor) {
            ObjectStorage objectStorage = storage.getIfAvailable();
            if (objectStorage == null) {
                throw new IllegalStateException(
                        "Excel 异步导入导出需要对象存储来承载结果文件，但容器中没有 ObjectStorage Bean："
                        + "请设置 shepherd.storage.enabled=true 并配置 shepherd.storage.*。"
                        + "只用同步导入导出的话，去掉 StringRedisTemplate 或不调用 AsyncExcelService 即可。");
            }
            SerialNoGenerator generator = serialNo.getIfAvailable();
            if (generator == null) {
                throw new IllegalStateException(
                        "Excel 异步导入导出需要 SerialNoGenerator 发任务号，但容器中没有该 Bean："
                        + "请确认 shepherd.serial-no 未被关闭，且 spring-boot-starter-data-redis 在 classpath 上。");
            }
            return new AsyncExcelService(store, objectStorage, generator, importer, properties,
                    taskExecutor::execute);
        }

        /**
         * 专用线程池：Boot 的 applicationTaskExecutor 默认 8 线程 + 无界队列，几个大导出就能
         * 占满它，把业务的 @Async 任务全堵在后面。
         *
         * <p>TaskDecorator 与 Boot 一样取唯一的一个，traceId 靠它透传。
         */
        @Bean
        @ConditionalOnMissingBean
        ExcelTaskExecutor excelTaskExecutor(ShepherdExcelProperties properties,
                                            ObjectProvider<TaskDecorator> decorator) {
            return new ExcelTaskExecutor(properties.getTask(), decorator.getIfUnique());
        }

        @Bean
        @ConditionalOnMissingBean
        @ConditionalOnProperty(prefix = "shepherd.excel.task", name = "endpoint-enabled",
                havingValue = "true", matchIfMissing = true)
        ExcelTaskController excelTaskController(AsyncExcelService service) {
            return new ExcelTaskController(service);
        }
    }
}
