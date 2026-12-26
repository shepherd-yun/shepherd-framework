package com.shepherdyun.boot.web.ratelimit;

import com.shepherdyun.boot.web.ClientIps;
import com.shepherdyun.boot.web.code.CommonResultCode;
import com.shepherdyun.boot.web.exception.BizException;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.security.Principal;

/**
 * 全局限流：同一客户端对所有 controller 接口的请求合计计数。
 *
 * <p>用拦截器而不是过滤器：此时登录用户已经识别出来，抛出的 {@link BizException} 也能由
 * 全局异常处理翻译成 {@code Result}。代价是被安全链拒绝的请求（401xx）不计数。
 */
@Slf4j
public class GlobalRateLimitInterceptor implements HandlerInterceptor {

    private static final String PREFIX = "shepherd.rate-limit.global.";

    private final RateLimiter limiter;
    private final ShepherdRateLimitProperties.Global properties;

    public GlobalRateLimitInterceptor(RateLimiter limiter, ShepherdRateLimitProperties.Global properties) {
        if (properties.getCount() <= 0) {
            throw new IllegalStateException(PREFIX + "count 必须大于 0；要关闭全局限流请设 enabled=false");
        }
        // Redis 过期时间以毫秒计，不足 1ms 会让 key 立即过期，限流静默失效
        if (properties.getPeriod().toMillis() <= 0) {
            throw new IllegalStateException(PREFIX + "period 必须至少为 1ms");
        }
        if (properties.getDimension() == RateLimit.Dimension.KEY) {
            throw new IllegalStateException(PREFIX + "dimension 不支持 key：全局限流没有方法参数可求值，"
                    + "请改用 user / ip / global，或在具体接口上使用 @RateLimit");
        }
        this.limiter = limiter;
        this.properties = properties;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        // 异步接口（SSE、Callable）结束时和 /error 转发都会再分发一次，不是新的请求；静态资源也不计
        if (request.getDispatcherType() != DispatcherType.REQUEST || !(handler instanceof HandlerMethod)) {
            return true;
        }
        if (increment(request) > properties.getCount()) {
            throw new BizException(CommonResultCode.RATE_LIMITED);
        }
        return true;
    }

    /**
     * 计数失败时放行：全局限流覆盖所有接口，Redis 故障时若跟着报错，本不依赖 Redis 的接口也会全部不可用。
     * {@code @RateLimit} 不这样处理，它守的是短信、登录这类放开了会出事的接口。
     */
    private long increment(HttpServletRequest request) {
        try {
            return limiter.increment(buildKey(request), properties.getPeriod());
        } catch (RuntimeException ex) {
            log.warn("全局限流计数失败，本次放行：{}", ex.toString());
            return 0;
        }
    }

    private String buildKey(HttpServletRequest request) {
        return properties.getKeyPrefix() + properties.getCount() + "/" + properties.getPeriod() + ":"
                + switch (properties.getDimension()) {
                    case GLOBAL -> "global";
                    case IP -> ip(request);
                    case USER -> user(request);
                    case KEY -> throw new IllegalStateException("构造时已拒绝");
                };
    }

    /**
     * 走 Servlet 标准接口而不是 SecurityContextHolder：starter-web 不带 Spring Security，直接引用会
     * NoClassDefFoundError。有安全链时它会包装 request，匿名用户返回 null。
     */
    private static String user(HttpServletRequest request) {
        Principal principal = request.getUserPrincipal();
        return principal == null ? ip(request) : "user:" + principal.getName();
    }

    private static String ip(HttpServletRequest request) {
        return "ip:" + ClientIps.resolve(request);
    }
}
