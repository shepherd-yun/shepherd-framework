package com.shepherdyun.boot.operationlog;

import com.shepherdyun.boot.audit.OperationLog;
import com.shepherdyun.boot.audit.OperationLogRecorder;
import org.jspecify.annotations.Nullable;
import org.springframework.aop.framework.autoproxy.AutoProxyUtils;
import org.springframework.aop.scope.ScopedProxyUtils;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.core.MethodIntrospector;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.annotation.AnnotationUtils;
import org.springframework.expression.ParseException;
import org.springframework.util.ClassUtils;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 启动时检查：用了 {@link OperationLog} 就必须有 {@link OperationLogRecorder}，且 bizId 表达式语法正确。
 *
 * <p>没有沿用「兜底 Bean 直接抛异常」的写法：本配置随 starter-web 进入所有下游，
 * 那样会逼没用到操作日志的项目也去实现 recorder。所以先找注解，找到了才要求。
 *
 * <p>只看 Bean 的类型，不实例化 Bean，懒加载的 Bean 也能检查到。
 */
public class OperationLogStartupValidator implements SmartInitializingSingleton {

    private final ConfigurableListableBeanFactory beanFactory;
    private final ObjectProvider<OperationLogRecorder> recorder;
    private final OperationLogExpressions expressions;

    public OperationLogStartupValidator(ConfigurableListableBeanFactory beanFactory,
                                        ObjectProvider<OperationLogRecorder> recorder,
                                        OperationLogExpressions expressions) {
        this.beanFactory = beanFactory;
        this.recorder = recorder;
        this.expressions = expressions;
    }

    @Override
    public void afterSingletonsInstantiated() {
        Set<String> annotated = new TreeSet<>();
        for (String beanName : beanFactory.getBeanNamesForType(Object.class, true, false)) {
            Class<?> type = ScopedProxyUtils.isScopedTarget(beanName) ? null : targetClass(beanName);
            if (type != null && AnnotationUtils.isCandidateClass(type, OperationLog.class)) {
                annotatedMethods(type).forEach((method, annotation) -> {
                    String name = ClassUtils.getUserClass(type).getName() + "." + method.getName();
                    validateExpression(name, annotation.bizId());
                    annotated.add(name);
                });
            }
        }
        if (!annotated.isEmpty() && recorder.getIfAvailable() == null) {
            throw new IllegalStateException("以下方法标了 @OperationLog，但容器里没有 OperationLogRecorder，"
                    + "日志无处保存：" + annotated + "。请选择其一："
                    + "1) 实现 OperationLogRecorder 并声明为 Bean，把日志写入自己的表；"
                    + "2) 设置 shepherd.operation-log.store=jdbc，使用内置的 sys_operation_log 表；"
                    + "3) 不需要操作日志时设置 shepherd.operation-log.enabled=false；"
                    + "4) 移除这些方法上的 @OperationLog");
        }
    }

    private void validateExpression(String methodName, String expression) {
        try {
            expressions.validate(expression);
        } catch (ParseException e) {
            throw new IllegalStateException(methodName + " 的 @OperationLog bizId 表达式有语法错误："
                    + expression, e);
        }
    }

    private static Map<Method, OperationLog> annotatedMethods(Class<?> type) {
        try {
            return MethodIntrospector.selectMethods(type, (MethodIntrospector.MetadataLookup<OperationLog>) method ->
                    AnnotatedElementUtils.findMergedAnnotation(method, OperationLog.class));
        } catch (LinkageError e) {
            // 方法签名引用了 classpath 上没有的可选依赖，这种类不会是业务 Bean
            return Map.of();
        }
    }

    private @Nullable Class<?> targetClass(String beanName) {
        try {
            return AutoProxyUtils.determineTargetClass(beanFactory, beanName);
        } catch (RuntimeException | LinkageError e) {
            // 与 Spring 的 EventListenerMethodProcessor 一致：取不到类型的 Bean 跳过
            return null;
        }
    }
}
