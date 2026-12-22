package com.shepherdyun.boot.audit;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * 业务代码向当前操作日志提交字段变更的入口。
 *
 * <p>基于 ThreadLocal，不跨线程。用栈而不是单个值：带 {@link OperationLog} 的方法可能互相调用，
 * 变更要各归各的日志。
 */
public final class OperationLogContext {

    private static final ThreadLocal<Deque<Scope>> SCOPES = new ThreadLocal<>();

    private OperationLogContext() {
    }

    /**
     * 追加字段变更，可多次调用。当前没有正在采集的日志时直接忽略，
     * 这样单测与定时任务可以绕过切面调用业务方法。
     */
    public static void changes(List<FieldChange> changes) {
        // copyOf 顺带拒绝 null 元素：在提交处就报错，不要拖到组装日志时
        List<FieldChange> added = List.copyOf(changes);
        Deque<Scope> scopes = SCOPES.get();
        if (scopes != null) {
            scopes.element().changes.addAll(added);
        }
    }

    /** 开始采集一条日志。供 Starter 的切面使用，业务代码不要调用。 */
    public static Scope open() {
        Deque<Scope> scopes = SCOPES.get();
        if (scopes == null) {
            scopes = new ArrayDeque<>();
            SCOPES.set(scopes);
        }
        Scope scope = new Scope();
        scopes.push(scope);
        return scope;
    }

    /** 一条日志的采集范围。 */
    public static final class Scope implements AutoCloseable {

        private final List<FieldChange> changes = new ArrayList<>();

        private Scope() {
        }

        public List<FieldChange> changes() {
            return List.copyOf(changes);
        }

        /** 最外层关闭时必须整个 remove：线程会被线程池复用。 */
        @Override
        public void close() {
            Deque<Scope> scopes = SCOPES.get();
            if (scopes == null) {
                return;
            }
            scopes.remove(this);
            if (scopes.isEmpty()) {
                SCOPES.remove();
            }
        }
    }
}
