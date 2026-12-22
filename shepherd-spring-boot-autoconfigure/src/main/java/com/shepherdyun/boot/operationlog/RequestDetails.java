package com.shepherdyun.boot.operationlog;

import com.shepherdyun.boot.web.ClientIps;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.util.ClassUtils;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** 当前请求的信息，非 Web 调用时各项为 null。 */
@Slf4j
record RequestDetails(@Nullable String clientIp, @Nullable String method, @Nullable String uri) {

    private static final RequestDetails NONE = new RequestDetails(null, null, null);

    private static final boolean SERVLET_PRESENT =
            isPresent("jakarta.servlet.http.HttpServletRequest")
                    && isPresent("org.springframework.web.context.request.ServletRequestAttributes");

    /** 请求上下文被带进异步线程时，请求对象可能已被容器回收，读它会抛异常；不能因此不执行业务方法。 */
    static RequestDetails current() {
        try {
            return SERVLET_PRESENT ? ServletReader.read() : NONE;
        } catch (RuntimeException e) {
            log.warn("操作日志读取请求信息失败", e);
            return NONE;
        }
    }

    private static boolean isPresent(String className) {
        return ClassUtils.isPresent(className, RequestDetails.class.getClassLoader());
    }

    /** 独立成类：非 Web 应用没有 servlet 相关的类，直接写在外层会在加载时报错。 */
    private static final class ServletReader {

        static RequestDetails read() {
            if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
                HttpServletRequest request = attributes.getRequest();
                return new RequestDetails(ClientIps.resolve(request), request.getMethod(), request.getRequestURI());
            }
            return NONE;
        }
    }
}
