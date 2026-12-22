package com.shepherdyun.boot.autoconfigure;

import com.shepherdyun.boot.audit.AuditorProvider;
import com.shepherdyun.boot.audit.OperationLogRecorder;
import com.shepherdyun.boot.operationlog.JdbcOperationLogRecorder;
import com.shepherdyun.boot.operationlog.OperationLogExpressions;
import com.shepherdyun.boot.operationlog.OperationLogInnerAspect;
import com.shepherdyun.boot.operationlog.OperationLogOuterAspect;
import com.shepherdyun.boot.operationlog.OperationLogStartupValidator;
import com.shepherdyun.boot.operationlog.OperationLogSupport;
import com.shepherdyun.boot.operationlog.ShepherdOperationLogProperties;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnSingleCandidate;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code @OperationLog} 的装配。
 *
 * <p>缺 AOP 或 spring-tx 时静默不装配（starter-web 两者都带）；
 * 装配后若有方法用了注解却没有 {@link OperationLogRecorder}，由 {@link OperationLogStartupValidator} 让启动失败。
 * 不要求 Web 环境：定时任务等应用同样需要操作日志。
 */
@AutoConfiguration(afterName = "org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration")
@ConditionalOnClass({Aspect.class, TransactionTemplate.class})
@ConditionalOnProperty(prefix = "shepherd.operation-log", name = "enabled",
                       havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(ShepherdOperationLogProperties.class)
public class ShepherdOperationLogAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public OperationLogExpressions operationLogExpressions() {
        return new OperationLogExpressions();
    }

    @Bean
    @ConditionalOnMissingBean
    public OperationLogSupport operationLogSupport(ObjectProvider<OperationLogRecorder> recorder,
                                                   ObjectProvider<AuditorProvider> auditorProvider,
                                                   ObjectProvider<PlatformTransactionManager> transactionManager,
                                                   OperationLogExpressions expressions) {
        return new OperationLogSupport(recorder, auditorProvider, transactionManager, expressions);
    }

    @Bean
    @ConditionalOnMissingBean
    public OperationLogOuterAspect operationLogOuterAspect(OperationLogSupport support) {
        return new OperationLogOuterAspect(support);
    }

    @Bean
    @ConditionalOnMissingBean
    public OperationLogInnerAspect operationLogInnerAspect(OperationLogSupport support) {
        return new OperationLogInnerAspect(support);
    }

    @Bean
    @ConditionalOnMissingBean
    public OperationLogStartupValidator operationLogStartupValidator(
            ConfigurableListableBeanFactory beanFactory, ObjectProvider<OperationLogRecorder> recorder,
            OperationLogExpressions expressions) {
        return new OperationLogStartupValidator(beanFactory, recorder, expressions);
    }

    /**
     * 选了内置存储却没有可用的 JdbcTemplate：不静默跳过，否则没有带注解的方法时毫无提示，
     * 有的话报的又是「没有 recorder」，看不出是配置没生效。
     */
    @Bean
    @ConditionalOnProperty(prefix = "shepherd.operation-log", name = "store", havingValue = "jdbc")
    @ConditionalOnMissingBean(OperationLogRecorder.class)
    public OperationLogRecorder missingJdbcOperationLogRecorder() {
        throw new IllegalStateException("shepherd.operation-log.store=jdbc 需要 spring-jdbc、Jackson 3 "
                + "和唯一的（或标了 @Primary 的）JdbcTemplate。请选择其一："
                + "1) 引入 shepherd-spring-boot-starter-mybatis 或 spring-boot-starter-jdbc，并配置 spring.datasource；"
                + "2) 有多个数据源时，给日志表所在的那个标上 @Primary；"
                + "3) 去掉该配置，自行实现 OperationLogRecorder");
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({JdbcTemplate.class, JsonMapper.class})
    @ConditionalOnProperty(prefix = "shepherd.operation-log", name = "store", havingValue = "jdbc")
    static class JdbcStoreConfiguration {

        @Bean
        @ConditionalOnSingleCandidate(JdbcTemplate.class)
        @ConditionalOnMissingBean(OperationLogRecorder.class)
        JdbcOperationLogRecorder jdbcOperationLogRecorder(JdbcTemplate jdbcTemplate) {
            return new JdbcOperationLogRecorder(jdbcTemplate);
        }
    }
}
