package com.shepherdyun.boot.operationlog;

import org.jspecify.annotations.Nullable;
import org.springframework.context.expression.MethodBasedEvaluationContext;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.core.ParameterNameDiscoverer;
import org.springframework.expression.Expression;
import org.springframework.expression.ParseException;
import org.springframework.expression.spel.standard.SpelExpressionParser;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** {@code @OperationLog(bizId = ...)} 的解析与求值，可用方法参数与 {@code #result}。 */
public class OperationLogExpressions {

    private final SpelExpressionParser parser = new SpelExpressionParser();
    private final ParameterNameDiscoverer parameterNames = new DefaultParameterNameDiscoverer();
    private final Map<String, Expression> expressions = new ConcurrentHashMap<>();

    /** @throws ParseException 语法错误 */
    public void validate(String expression) {
        if (!expression.isBlank()) {
            parse(expression);
        }
    }

    public @Nullable String evaluate(String expression, Method method, @Nullable Object[] args,
                                     @Nullable Object result) {
        if (expression.isBlank()) {
            return null;
        }
        var context = new MethodBasedEvaluationContext(null, method, args, parameterNames);
        context.setVariable("result", result);
        Object value = parse(expression).getValue(context);
        return value == null ? null : value.toString();
    }

    private Expression parse(String expression) {
        return expressions.computeIfAbsent(expression, parser::parseExpression);
    }
}
