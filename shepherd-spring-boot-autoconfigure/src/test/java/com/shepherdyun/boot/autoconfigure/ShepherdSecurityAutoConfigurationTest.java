package com.shepherdyun.boot.autoconfigure;

import com.shepherdyun.boot.security.JwtTokenProvider;
import com.shepherdyun.boot.security.LoginTokenStore;
import com.shepherdyun.boot.security.LoginUser;
import com.shepherdyun.boot.security.ShepherdSecurityProperties;
import com.shepherdyun.boot.web.code.CommonResultCode;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;

@ExtendWith(OutputCaptureExtension.class)
class ShepherdSecurityAutoConfigurationTest {

    private static final String SECRET = "test-secret-key-that-is-at-least-32-bytes-long!!";

    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ShepherdSecurityAutoConfiguration.class))
            .withUserConfiguration(TestConfig.class)
            .withPropertyValues("shepherd.security.jwt.secret=" + SECRET,
                    "shepherd.security.permit-urls=/public");

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    static class TestConfig {
        @Bean JsonMapper jsonMapper() { return JsonMapper.builder().build(); }
        @Bean LoginTokenStore loginTokenStore() { return new StubTokenStore(); }
        @Bean ProbeController probeController() { return new ProbeController(); }
    }

    static class StubTokenStore implements LoginTokenStore {
        private BooleanSupplier validity = () -> true;

        @Override public void save(Long userId, String jti, long ttlSeconds) { }
        @Override public boolean isValid(Long userId, String jti) { return validity.getAsBoolean(); }
        @Override public void revoke(Long userId, String jti) { }
    }

    @RestController
    static class ProbeController {
        @GetMapping("/sync")  String sync()            { return "ok"; }
        @GetMapping("/public") String open()           { return "open"; }
        @GetMapping("/async") Callable<String> async() { return () -> "streamed"; }
    }

    private static MockMvc mvc(WebApplicationContext context) {
        return MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class))
                .build();
    }

    private static String bearer(WebApplicationContext context) {
        LoginUser user = new LoginUser(1L, "alice", List.of("USER"), "jti-1");
        return "Bearer " + context.getBean(JwtTokenProvider.class).generateAccessToken(user);
    }

    private static String bearerSignedWith(String secret, long ttlSeconds) {
        ShepherdSecurityProperties.Jwt props = new ShepherdSecurityProperties.Jwt();
        props.setSecret(secret);
        props.setAccessTtlSeconds(ttlSeconds);
        LoginUser user = new LoginUser(1L, "alice", List.of("USER"), "jti-1");
        return "Bearer " + new JwtTokenProvider(props).generateAccessToken(user);
    }

    private static void assertCode(WebApplicationContext context, String authorization, CommonResultCode expected)
            throws Exception {
        mvc(context).perform(get("/sync").header("Authorization", authorization))
                .andExpect(jsonPath("$.code").value(expected.getCode()));
    }

    /** 未登录按框架约定返回 HTTP 200 + Result.code=UNAUTHORIZED，见 RestAuthEntryPoint。 */
    @Test
    void request_without_token_is_rejected() {
        runner.run(context -> mvc(context).perform(get("/sync"))
                .andExpect(jsonPath("$.code").value(CommonResultCode.UNAUTHORIZED.getCode())));
    }

    @Test
    void authenticated_sync_request_passes() {
        runner.run(context -> mvc(context)
                .perform(get("/sync").header("Authorization", bearer(context)))
                .andExpect(content().string("ok")));
    }

    /**
     * Callable / DeferredResult / SseEmitter 的结果在 ASYNC 分发里写出。JWT 过滤器（OncePerRequestFilter）
     * 默认不在异步分发上再跑一遍，无状态链又不保存 SecurityContext，若链对 ASYNC 分发也要求认证，
     * 原请求已鉴过权的流会在这里被当成未登录掐断。
     */
    @Test
    void async_dispatch_of_authenticated_request_is_not_rejected() {
        runner.run(context -> {
            MockMvc mvc = mvc(context);
            MvcResult started = mvc.perform(get("/async").header("Authorization", bearer(context)))
                    .andExpect(request().asyncStarted())
                    .andReturn();

            mvc.perform(asyncDispatch(started))
                    .andExpect(content().string("streamed"));
        });
    }

    /** 过滤器吞掉解析异常后，具体原因要能传到 EntryPoint，否则过期、伪造、没带 token 在前端看来毫无区别。 */
    @Test
    void expired_token_is_rejected_as_expired() {
        runner.run(context -> assertCode(context, bearerSignedWith(SECRET, -60), CommonResultCode.TOKEN_EXPIRED));
    }

    @Test
    void forged_token_is_rejected_as_invalid() {
        runner.run(context -> assertCode(context,
                bearerSignedWith("another-secret-key-that-is-32-bytes-long!!", 60), CommonResultCode.TOKEN_INVALID));
    }

    @Test
    void revoked_token_is_rejected_as_unauthorized() {
        runner.run(context -> {
            context.getBean(StubTokenStore.class).validity = () -> false;
            assertCode(context, bearer(context), CommonResultCode.UNAUTHORIZED);
        });
    }

    /** 前端常给所有请求都带 token，过期 token 不能让登录、刷新这类公开接口也失败，所以过滤器里不能直接拒绝。 */
    @Test
    void bad_token_does_not_block_a_permitted_url() {
        runner.run(context -> mvc(context)
                .perform(get("/public").header("Authorization", bearerSignedWith(SECRET, -60)))
                .andExpect(content().string("open")));
    }

    /** 线上通常只开 INFO：拒绝原因要在默认级别下就能查到，但外部可批量触发，不能打栈。 */
    @Test
    void rejection_reasons_are_logged_at_info_or_above_without_stack_trace(CapturedOutput output) {
        runner.run(context -> {
            assertCode(context, bearerSignedWith(SECRET, -60), CommonResultCode.TOKEN_EXPIRED);
            assertCode(context, bearerSignedWith("another-secret-key-that-is-32-bytes-long!!", 60),
                    CommonResultCode.TOKEN_INVALID);
            context.getBean(StubTokenStore.class).validity = () -> false;
            assertCode(context, bearer(context), CommonResultCode.UNAUTHORIZED);

            assertThat(output.getOut())
                    .containsPattern("INFO .*JWT rejected: expired, GET /sync")
                    .containsPattern("WARN .*JWT rejected: code=40101, GET /sync, cause=.*SignatureException")
                    .containsPattern("INFO .*JWT rejected: login state not found .*userId=1, jti=jti-1")
                    .doesNotContain("\tat io.jsonwebtoken");
        });
    }

    /** 登录态存储故障若报成 401xx，前端会把所有在线用户登出，而日志里又看不出 Redis 出了问题。 */
    @Test
    void token_store_failure_is_reported_as_system_error_not_as_logged_out(CapturedOutput output) {
        runner.run(context -> {
            context.getBean(StubTokenStore.class).validity = () -> {
                throw new IllegalStateException("redis down");
            };
            assertCode(context, bearer(context), CommonResultCode.SYSTEM_ERROR);
            assertThat(output).contains("ERROR").contains("java.lang.IllegalStateException: redis down");

            mvc(context).perform(get("/public").header("Authorization", bearer(context)))
                    .andExpect(content().string("open"));
        });
    }
}
