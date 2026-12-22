package com.shepherdyun.boot.operationlog;

import com.shepherdyun.boot.audit.AuditorProvider;
import com.shepherdyun.boot.audit.OperationLogRecord;
import com.shepherdyun.boot.audit.OperationLogRecorder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.aop.AopAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/** 两层切面的测试共用件。走真实的 Boot 事务代理，只有事务管理器与 recorder 是内存实现。 */
final class OperationLogFixtures {

    private OperationLogFixtures() {
    }

    static ApplicationContextRunner runner() {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        TransactionAutoConfiguration.class, AopAutoConfiguration.class))
                .withUserConfiguration(AspectConfig.class)
                .withBean(RecordingRecorder.class)
                .withBean(Events.class);
    }

    /** 事务动作与日志写入按发生顺序记在一起，断言的就是相对顺序。 */
    static class Events extends ArrayList<String> {
    }

    @Configuration(proxyBeanMethods = false)
    static class AspectConfig {
        @Bean
        OperationLogSupport operationLogSupport(ObjectProvider<OperationLogRecorder> recorder,
                                                ObjectProvider<AuditorProvider> auditor,
                                                ObjectProvider<PlatformTransactionManager> tm) {
            return new OperationLogSupport(recorder, auditor, tm, new OperationLogExpressions());
        }

        @Bean
        OperationLogOuterAspect operationLogOuterAspect(OperationLogSupport support) {
            return new OperationLogOuterAspect(support);
        }

        @Bean
        OperationLogInnerAspect operationLogInnerAspect(OperationLogSupport support) {
            return new OperationLogInnerAspect(support);
        }
    }

    static class RecordingRecorder implements OperationLogRecorder {
        final List<OperationLogRecord> records = new ArrayList<>();
        final Events events;
        RuntimeException failure;

        RecordingRecorder(Events events) {
            this.events = events;
        }

        @Override
        public void record(OperationLogRecord record) {
            if (failure != null) {
                throw failure;
            }
            records.add(record);
            events.add(record.success() ? "record:success" : "record:failure");
        }

        OperationLogRecord only() {
            org.assertj.core.api.Assertions.assertThat(records).hasSize(1);
            return records.getFirst();
        }
    }

    static class RecordingTransactionManager extends AbstractPlatformTransactionManager {
        private final ThreadLocal<Deque<Object>> active = ThreadLocal.withInitial(ArrayDeque::new);
        private final Events events;
        boolean failNextCommit;

        RecordingTransactionManager(Events events) {
            this.events = events;
        }

        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected boolean isExistingTransaction(Object transaction) {
            return !active.get().isEmpty();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
            active.get().push(transaction);
            events.add("BEGIN");
        }

        @Override
        protected Object doSuspend(Object transaction) {
            return active.get().pop();
        }

        @Override
        protected void doResume(Object transaction, Object suspended) {
            active.get().push(suspended);
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
            if (failNextCommit) {
                failNextCommit = false;
                events.add("COMMIT_FAILED");
                throw new TransactionSystemException("commit failed");
            }
            events.add("COMMIT");
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
            events.add("ROLLBACK");
        }

        @Override
        protected void doSetRollbackOnly(DefaultTransactionStatus status) {
        }

        @Override
        protected void doCleanupAfterCompletion(Object transaction) {
            active.get().pop();
        }
    }
}
