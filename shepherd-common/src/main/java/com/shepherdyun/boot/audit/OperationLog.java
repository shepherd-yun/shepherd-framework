package com.shepherdyun.boot.audit;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 标在业务方法上，每次调用产生一条操作日志，交给下游实现的 {@link OperationLogRecorder} 保存。
 *
 * <p>建议标在带 {@code @Transactional} 的 service 方法上：成功日志会与业务写在同一事务里，
 * 改动提交了就一定有日志。标在 controller 上也能用，但那时业务事务已经提交，日志只能独立写入。
 *
 * <p>靠 Spring 代理生效，同类内部自调用不产生日志。
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface OperationLog {

    /** 业务模块，如「订单」。 */
    String module();

    /** 动作，如「修改」。 */
    String action();

    /**
     * 业务对象 id，SpEL，可用方法参数与返回值，如 {@code #req.id}、{@code #result}。
     * 参数名依赖编译参数 {@code -parameters}（继承 shepherd-parent 即已开启），否则改用 {@code #p0}。
     */
    String bizId() default "";
}
