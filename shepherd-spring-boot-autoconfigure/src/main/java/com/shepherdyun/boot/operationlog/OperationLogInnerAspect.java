package com.shepherdyun.boot.operationlog;

import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 操作日志的内层切面，处在事务之内：业务成功后、提交之前写日志，两者同一事务。
 *
 * <p>事务 advisor 默认也是最低优先级，同级时它排在 {@code @Aspect} 之前，本切面因此在它里面。
 * 这个顺序由 {@code OperationLogTransactionTest} 钉死；万一不成立，外层会独立补写，不会漏记。
 */
@Aspect
@Order(Ordered.LOWEST_PRECEDENCE)
public class OperationLogInnerAspect {

    private final OperationLogSupport support;

    public OperationLogInnerAspect(OperationLogSupport support) {
        this.support = support;
    }

    @Around("@annotation(com.shepherdyun.boot.audit.OperationLog)")
    public Object around(ProceedingJoinPoint pjp) throws Throwable {
        Object result = pjp.proceed();
        // 正在写日志时，栈顶是触发写入的那次业务调用，不是本次调用
        OperationLogSupport.Call call = support.isWriting() ? null : support.current();
        if (call != null
                && TransactionSynchronizationManager.isActualTransactionActive()
                && !TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            support.recordInCurrentTransaction(call, result);
        }
        return result;
    }
}
