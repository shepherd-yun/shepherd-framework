package com.shepherdyun.boot.operationlog;

import com.shepherdyun.boot.audit.AuditorProvider;
import com.shepherdyun.boot.audit.OperationLog;
import com.shepherdyun.boot.audit.OperationLogContext;
import com.shepherdyun.boot.audit.OperationLogRecord;
import com.shepherdyun.boot.audit.OperationLogRecorder;
import com.shepherdyun.boot.web.exception.BizException;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.jspecify.annotations.Nullable;
import org.slf4j.MDC;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.lang.reflect.Method;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * 两层切面共用的逻辑：维护正在执行的调用、组装日志、写入。
 *
 * <p>依赖一律用 {@link ObjectProvider} 在调用时才取：没有 recorder 时切面仍能创建，
 * 由 {@link OperationLogStartupValidator} 给出可操作的报错；recorder 又常依赖被切面拦截的业务 Bean，
 * 延迟获取可避免循环依赖与连带的提前创建。
 */
@Slf4j
public class OperationLogSupport {

    private final ObjectProvider<OperationLogRecorder> recorder;
    private final ObjectProvider<AuditorProvider> auditorProvider;
    private final ObjectProvider<PlatformTransactionManager> transactionManager;
    private final OperationLogExpressions expressions;

    /** 用栈：带注解的方法可能互相调用。 */
    private final ThreadLocal<Deque<Call>> calls = new ThreadLocal<>();
    private final ThreadLocal<Boolean> writing = new ThreadLocal<>();

    public OperationLogSupport(ObjectProvider<OperationLogRecorder> recorder,
                               ObjectProvider<AuditorProvider> auditorProvider,
                               ObjectProvider<PlatformTransactionManager> transactionManager,
                               OperationLogExpressions expressions) {
        this.recorder = recorder;
        this.auditorProvider = auditorProvider;
        this.transactionManager = transactionManager;
        this.expressions = expressions;
    }

    Call begin(ProceedingJoinPoint pjp) {
        Method method = resolveMethod(pjp);
        OperationLog annotation = AnnotatedElementUtils.findMergedAnnotation(method, OperationLog.class);
        if (annotation == null) {
            throw new IllegalStateException(method + " 上找不到 @OperationLog");
        }
        Call call = new Call(annotation, pjp.getTarget(), method, pjp.getArgs(), currentOperator(),
                RequestDetails.current(), MDC.get("traceId"));
        Deque<Call> stack = calls.get();
        if (stack == null) {
            stack = new ArrayDeque<>();
            calls.set(stack);
        }
        stack.push(call);
        return call;
    }

    void end(Call call) {
        call.scope.close();
        Deque<Call> stack = calls.get();
        stack.remove(call);
        if (stack.isEmpty()) {
            calls.remove();
        }
    }

    @Nullable Call current() {
        Deque<Call> stack = calls.get();
        return stack == null ? null : stack.peek();
    }

    /** recorder 正在执行。期间调用到的带注解方法不再产生日志，否则会无限递归。 */
    boolean isWriting() {
        return writing.get() != null;
    }

    /** 入参校验没通过、方法体没执行：与其他「进入方法前就被拒绝」的请求一样，不产生日志。 */
    boolean isArgumentRejection(Call call, Throwable error) {
        return ArgumentRejections.matches(error, call.target, call.method, call.args);
    }

    /** 在当前事务里写成功日志。异常不拦截，让业务一并回滚。 */
    void recordInCurrentTransaction(Call call, @Nullable Object result) {
        write(successRecord(call, result));
        call.recorded = true;
    }

    void recordSuccessIndependently(Call call, @Nullable Object result) {
        writeIndependently(successRecord(call, result));
    }

    void recordFailure(Call call, Throwable error) {
        // 业务异常的文案本就面向用户；其他异常的 message 可能带 SQL、连接串，只留类名
        String message = error instanceof BizException ? error.getMessage() : error.getClass().getName();
        writeIndependently(toRecord(call, bizId(call, null, true), false, message));
    }

    /**
     * 用新事务写，不受业务事务已回滚或只读的影响。此时业务结果已定，写失败只能打日志留底，
     * 不能再抛出去盖掉业务自己的返回值或异常——包括驱动类缺失之类的 Error，所以捕获 Throwable。
     */
    private void writeIndependently(OperationLogRecord record) {
        try {
            PlatformTransactionManager tm = transactionManager.getIfUnique();
            if (tm == null) {
                write(record);
                return;
            }
            TransactionTemplate template = new TransactionTemplate(tm);
            template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            template.executeWithoutResult(status -> write(record));
        } catch (Throwable e) {
            log.error("操作日志写入失败，内容：{}", record, e);
        }
    }

    private void write(OperationLogRecord record) {
        writing.set(Boolean.TRUE);
        try {
            recorder.getObject().record(record);
        } finally {
            writing.remove();
        }
    }

    private OperationLogRecord successRecord(Call call, @Nullable Object result) {
        return toRecord(call, bizId(call, result, false), true, null);
    }

    private OperationLogRecord toRecord(Call call, @Nullable String bizId, boolean success,
                                        @Nullable String errorMessage) {
        // 登录接口进入时还没有登录态，结束时再取一次
        Long operatorId = call.operatorId != null ? call.operatorId : currentOperator();
        return new OperationLogRecord(call.annotation.module(), call.annotation.action(), bizId, operatorId,
                call.occurredAt, Duration.ofNanos(System.nanoTime() - call.startNanos), success, errorMessage,
                call.request.clientIp(), call.request.method(), call.request.uri(), call.traceId,
                call.scope.changes());
    }

    /** 求值失败不影响业务。业务失败时没有返回值，用到 #result 的表达式出错是正常的，不必告警。 */
    private @Nullable String bizId(Call call, @Nullable Object result, boolean failed) {
        try {
            return expressions.evaluate(call.annotation.bizId(), call.method, call.args, result);
        } catch (Exception e) {
            if (!failed) {
                log.warn("{} 的 @OperationLog bizId 表达式求值失败：{}", call.method, call.annotation.bizId(), e);
            }
            return null;
        }
    }

    /** 取不到操作人只影响这一个字段，不能让业务方法失败，也不能盖掉业务自己的异常。 */
    private @Nullable Long currentOperator() {
        try {
            AuditorProvider provider = auditorProvider.getIfAvailable();
            return provider == null ? null : provider.currentUserId().orElse(null);
        } catch (Exception e) {
            log.warn("操作日志获取操作人失败", e);
            return null;
        }
    }

    /** 拿实现类上的方法：接口代理时签名里是接口方法，注解与参数名都在实现类上。 */
    private static Method resolveMethod(ProceedingJoinPoint pjp) {
        Method method = ((MethodSignature) pjp.getSignature()).getMethod();
        Object target = pjp.getTarget();
        return target == null ? method : AopUtils.getMostSpecificMethod(method, target.getClass());
    }

    /** 一次带注解的方法调用。请求与 traceId 在进入时就取好，避免执行过程中上下文被清掉。 */
    static final class Call {
        private final OperationLog annotation;
        private final @Nullable Object target;
        private final Method method;
        private final @Nullable Object[] args;
        private final @Nullable Long operatorId;
        private final RequestDetails request;
        private final @Nullable String traceId;
        private final Instant occurredAt = Instant.now();
        private final long startNanos = System.nanoTime();
        private final OperationLogContext.Scope scope = OperationLogContext.open();
        private boolean recorded;

        private Call(OperationLog annotation, @Nullable Object target, Method method, @Nullable Object[] args,
                     @Nullable Long operatorId, RequestDetails request, @Nullable String traceId) {
            this.annotation = annotation;
            this.target = target;
            this.method = method;
            this.args = args;
            this.operatorId = operatorId;
            this.request = request;
            this.traceId = traceId;
        }

        boolean isRecorded() {
            return recorded;
        }
    }
}
