package com.shepherdyun.boot.operationlog;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import org.jspecify.annotations.Nullable;
import org.springframework.util.ClassUtils;
import org.springframework.validation.method.MethodValidationException;

import java.lang.reflect.Method;

/**
 * 识别「{@code @Validated} 类的入参校验没通过，方法体根本没执行」。
 *
 * <p>方法校验的 advisor 追加在代理链末尾，处在操作日志切面之内，校验失败会被当成业务失败；
 * 不跳过的话，非法请求就能刷日志表。返回值校验、方法体里调用别处引发的校验异常是真实的失败，不在此列。
 */
final class ArgumentRejections {

    private static final boolean VALIDATION_PRESENT = ClassUtils.isPresent(
            "jakarta.validation.ConstraintViolationException", ArgumentRejections.class.getClassLoader());

    private ArgumentRejections() {
    }

    static boolean matches(Throwable error, @Nullable Object target, Method method, @Nullable Object[] args) {
        if (error instanceof MethodValidationException e) {
            return !e.isForReturnValue() && e.getTarget() == target && e.getMethod().getName().equals(method.getName());
        }
        return VALIDATION_PRESENT && JakartaValidation.matches(error, target, args);
    }

    /** 独立成类：jakarta.validation 是可选依赖。 */
    private static final class JakartaValidation {

        static boolean matches(Throwable error, @Nullable Object target, @Nullable Object[] args) {
            return error instanceof ConstraintViolationException e
                    && e.getConstraintViolations() != null
                    && e.getConstraintViolations().stream().anyMatch(v -> isForCall(v, target, args));
        }

        private static boolean isForCall(ConstraintViolation<?> violation, @Nullable Object target,
                                         @Nullable Object[] args) {
            // 只有入参校验才有 executableParameters
            Object[] validated = violation.getExecutableParameters();
            if (validated == null || violation.getRootBean() != target || validated.length != args.length) {
                return false;
            }
            for (int i = 0; i < args.length; i++) {
                if (validated[i] != args[i]) {
                    return false;
                }
            }
            return true;
        }
    }
}
