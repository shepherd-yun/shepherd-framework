package com.shepherdyun.boot.autoconfigure;

import com.shepherdyun.boot.audit.AuditorProvider;
import com.shepherdyun.boot.audit.OperationLogRecorder;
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
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * {@code @OperationLog} 的装配。
 *
 * <p>缺 AOP 或 spring-tx 时静默不装配（starter-web 两者都带）；
 * 装配后若有方法用了注解却没有 {@link OperationLogRecorder}，由 {@link OperationLogStartupValidator} 让启动失败。
 * 不要求 Web 环境：定时任务等应用同样需要操作日志。
 */
@AutoConfiguration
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
}
