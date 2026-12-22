package com.shepherdyun.boot.operationlog;

import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;

/**
 * 操作日志的外层切面，处在事务之外：只有在这里才看得到提交失败，也只有在这里写失败日志才不会随业务一起回滚。
 * 与 {@link OperationLogInnerAspect} 配合使用，缺一不可。
 */
@Aspect
@Order(Ordered.LOWEST_PRECEDENCE - 1)
public class OperationLogOuterAspect {

    private final OperationLogSupport support;

    public OperationLogOuterAspect(OperationLogSupport support) {
        this.support = support;
    }

    @Around("@annotation(com.shepherdyun.boot.audit.OperationLog)")
    public Object around(ProceedingJoinPoint pjp) throws Throwable {
        if (support.isWriting()) {
            return pjp.proceed();
        }
        OperationLogSupport.Call call = support.begin(pjp);
        try {
            Object result;
            try {
                result = pjp.proceed();
            } catch (Throwable ex) {
                if (!support.isArgumentRejection(call, ex)) {
                    support.recordFailure(call, ex);
                }
                throw ex;
            }
            // 没有事务、只读事务，或下游改了事务切面的顺序导致内层看不到事务时，在这里补上
            if (!call.isRecorded()) {
                support.recordSuccessIndependently(call, result);
            }
            return result;
        } finally {
            support.end(call);
        }
    }
}
