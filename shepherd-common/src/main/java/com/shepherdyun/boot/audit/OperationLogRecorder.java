package com.shepherdyun.boot.audit;

/**
 * 操作日志的保存方式，由下游实现并声明为 Bean。表结构、保留期限各项目不同，Starter 不提供默认实现；
 * 用了 {@link OperationLog} 却没有实现时启动失败。
 *
 * <p>在业务线程里同步调用，且成功日志处于业务事务中：<b>这里抛异常会让业务一并回滚</b>。
 * 这是有意的——审计要求改动与日志同生共死。改成异步或发 MQ 时，要自行承担丢日志的风险。
 *
 * <p>执行期间调用到的 {@link OperationLog} 方法不再产生日志，否则保存日志又产生日志，会无限递归。
 */
@FunctionalInterface
public interface OperationLogRecorder {
    void record(OperationLogRecord record);
}
