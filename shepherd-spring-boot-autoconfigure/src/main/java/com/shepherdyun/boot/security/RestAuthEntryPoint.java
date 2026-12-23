package com.shepherdyun.boot.security;

import com.shepherdyun.boot.web.code.CommonResultCode;
import com.shepherdyun.boot.web.code.ErrorCode;
import com.shepherdyun.boot.web.vo.Result;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 未认证请求的响应出口。优先用 {@link JwtAuthenticationFilter} 记下的具体错误码，
 * 没有记录（没带 token、已登出或被踢）时返回 {@code 40100}。
 */
@Slf4j
public class RestAuthEntryPoint implements AuthenticationEntryPoint {

    private final JsonMapper objectMapper;

    public RestAuthEntryPoint(JsonMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response, AuthenticationException ex)
            throws IOException {
        ErrorCode code = request.getAttribute(JwtAuthenticationFilter.FAILURE_ATTRIBUTE) instanceof ErrorCode failure
                ? failure : CommonResultCode.UNAUTHORIZED;
        // 没带 token 的请求会被扫描器大量触发，只记 debug；其余原因过滤器已按 info/warn/error 记过
        log.debug("Unauthenticated request rejected: {} {} code={}",
                request.getMethod(), request.getRequestURI(), code.getCode());
        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        objectMapper.writeValue(response.getWriter(), Result.fail(code));
    }
}
