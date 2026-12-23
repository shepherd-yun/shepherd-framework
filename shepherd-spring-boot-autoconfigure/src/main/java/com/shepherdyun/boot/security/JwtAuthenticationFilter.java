package com.shepherdyun.boot.security;

import com.shepherdyun.boot.web.code.CommonResultCode;
import com.shepherdyun.boot.web.exception.BizException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

/**
 * 从 access token 识别当前用户。只负责识别、不负责拒绝：认证失败时记下错误码并照常放行，
 * 由后面的授权规则决定这个接口是否需要登录，需要时再由 {@link RestAuthEntryPoint} 按记下的错误码响应。
 *
 * <p>不在这里直接拒绝或抛异常，原因有二：前端常给所有请求都带 token，直接拒绝会让 permit-urls
 * 里的登录、刷新接口因旧 token 过期而失败；本过滤器排在 {@code ExceptionTranslationFilter} 之前，
 * 也不在 {@code DispatcherServlet} 内，抛出的异常没有人能翻译成 {@code Result}。
 */
@Slf4j
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    /** 认证失败的 {@code ErrorCode}，供 {@link RestAuthEntryPoint} 读取。 */
    static final String FAILURE_ATTRIBUTE = JwtAuthenticationFilter.class.getName() + ".FAILURE";

    private final JwtTokenProvider tokenProvider;
    private final LoginTokenStore tokenStore;

    public JwtAuthenticationFilter(JwtTokenProvider tokenProvider, LoginTokenStore tokenStore) {
        this.tokenProvider = tokenProvider;
        this.tokenStore = tokenStore;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        if (header != null && header.startsWith("Bearer ")) {
            authenticate(request, header.substring(7));
        }
        chain.doFilter(request, response);
    }

    private void authenticate(HttpServletRequest request, String token) {
        try {
            LoginUser user = tokenProvider.parseAccess(token);
            if (!tokenStore.isValid(user.userId(), user.jti())) {
                log.info("JWT rejected: login state not found (logged out, kicked or expired), userId={}, jti={}, {} {}",
                        user.userId(), user.jti(), request.getMethod(), request.getRequestURI());
                return;
            }
            List<SimpleGrantedAuthority> authorities = user.roles().stream()
                    .map(r -> new SimpleGrantedAuthority("ROLE_" + r))
                    .toList();
            var auth = new UsernamePasswordAuthenticationToken(user, null, authorities);
            auth.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
            SecurityContextHolder.getContext().setAuthentication(auth);
        } catch (BizException ex) {
            // 过期是正常现象，记 info；其余多半是密钥不一致或伪造，记 warn。
            // 都不打栈：外部可批量触发，会刷屏。cause 才说得清是签名不匹配还是格式错误
            int code = ex.getErrorCode().getCode();
            if (code == CommonResultCode.TOKEN_EXPIRED.getCode()) {
                log.info("JWT rejected: expired, {} {}, cause={}",
                        request.getMethod(), request.getRequestURI(), String.valueOf(ex.getCause()));
            } else {
                log.warn("JWT rejected: code={}, {} {}, cause={}",
                        code, request.getMethod(), request.getRequestURI(), String.valueOf(ex.getCause()));
            }
            request.setAttribute(FAILURE_ATTRIBUTE, ex.getErrorCode());
        } catch (RuntimeException ex) {
            // 多半是 LoginTokenStore（Redis）故障。报成 401xx 会让前端把在线用户全部登出，也掩盖了真正的问题
            log.error("JWT authentication failed unexpectedly", ex);
            request.setAttribute(FAILURE_ATTRIBUTE, CommonResultCode.SYSTEM_ERROR);
        }
    }
}
