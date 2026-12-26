package com.shepherdyun.boot.autoconfigure;

import com.shepherdyun.boot.security.LoginUser;
import com.shepherdyun.boot.web.ratelimit.RateLimiter;
import jakarta.servlet.DispatcherType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.servletapi.SecurityContextHolderAwareRequestFilter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 请求真正经过 DispatcherServlet，验证 shepherd.rate-limit.global.* 的装配与计数口径。 */
class ShepherdGlobalRateLimitAutoConfigurationTest {

    private static final String ENABLED = "shepherd.rate-limit.global.enabled=true";
    private static final String COUNT_2 = "shepherd.rate-limit.global.count=2";

    private final WebApplicationContextRunner withoutLimiter = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    JacksonAutoConfiguration.class, ShepherdWebAutoConfiguration.class,
                    ShepherdRateLimitAutoConfiguration.class, ShepherdGlobalRateLimitAutoConfiguration.class))
            .withUserConfiguration(MvcConfig.class);

    private final WebApplicationContextRunner runner =
            withoutLimiter.withBean(RateLimiter.class, FakeLimiter::new);

    static class FakeLimiter implements RateLimiter {
        final Map<String, Long> counts = new LinkedHashMap<>();
        final Map<String, Duration> windows = new LinkedHashMap<>();

        @Override
        public long increment(String key, Duration window) {
            windows.put(key, window);
            return counts.merge(key, 1L, Long::sum);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    static class MvcConfig {
        @Bean ProbeController probeController() { return new ProbeController(); }
    }

    @RestController
    static class ProbeController {
        @GetMapping("/a") String a() { return "a"; }
        @GetMapping("/b") String b() { return "b"; }
        @GetMapping("/actuator/probe") String actuator() { return "up"; }
        @GetMapping("/worker/claim") String worker() { return "none"; }
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void disabled_by_default() {
        runner.run(ctx -> {
            call(mvc(ctx), "/a", "1.1.1.1");
            assertThat(limiter(ctx).counts).isEmpty();
        });
    }

    /** 与 @RateLimit 的关键区别：换着接口刷也只有一份额度。 */
    @Test
    void all_endpoints_share_one_counter_per_client() {
        runner.withPropertyValues(ENABLED, COUNT_2).run(ctx -> {
            MockMvc mvc = mvc(ctx);
            expectPassed(call(mvc, "/a", "1.1.1.1"));
            expectPassed(call(mvc, "/b", "1.1.1.1"));
            call(mvc, "/a", "1.1.1.1").andExpect(status().isOk()).andExpect(jsonPath("$.code").value(42900));
            expectPassed(call(mvc, "/a", "2.2.2.2"));
        });
    }

    @Test
    void defaults_to_300_requests_per_minute() {
        runner.withPropertyValues(ENABLED).run(ctx -> {
            MockMvc mvc = mvc(ctx);
            for (int i = 0; i < 300; i++) {
                expectPassed(call(mvc, "/a", "1.1.1.1"));
            }
            call(mvc, "/a", "1.1.1.1").andExpect(jsonPath("$.code").value(42900));
            assertThat(limiter(ctx).windows.values()).containsExactly(Duration.ofMinutes(1));
        });
    }

    @Test
    void logged_in_users_are_counted_by_user_id_across_ips_and_token_rotation() {
        runner.withPropertyValues(ENABLED).run(ctx -> {
            MockMvc mvc = mvc(ctx);
            login(7L, "jti-1");
            call(mvc, "/a", "1.1.1.1");
            login(7L, "jti-2");
            call(mvc, "/a", "2.2.2.2");
            login(8L, "jti-3");
            call(mvc, "/a", "1.1.1.1");
            assertThat(limiter(ctx).counts.values()).containsExactly(2L, 1L);
            assertThat(limiter(ctx).counts.keySet()).first().asString().endsWith(":user:7");
        });
    }

    /** 匿名请求若都算作 anonymousUser，会共享一个计数器互相误伤。 */
    @Test
    void anonymous_requests_fall_back_to_ip() {
        runner.withPropertyValues(ENABLED).run(ctx -> {
            authenticate(new AnonymousAuthenticationToken("k", "anonymousUser",
                    AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")));
            call(mvc(ctx), "/a", "1.1.1.1");
            assertThat(limiter(ctx).counts.keySet()).singleElement().asString().endsWith(":ip:1.1.1.1");
        });
    }

    @Test
    void ip_dimension_ignores_the_logged_in_user() {
        runner.withPropertyValues(ENABLED, "shepherd.rate-limit.global.dimension=ip").run(ctx -> {
            login(7L, "jti-1");
            call(mvc(ctx), "/a", "1.1.1.1");
            assertThat(limiter(ctx).counts.keySet()).singleElement().asString().endsWith(":ip:1.1.1.1");
        });
    }

    @Test
    void global_dimension_shares_one_counter_across_clients() {
        runner.withPropertyValues(ENABLED, "shepherd.rate-limit.global.dimension=global").run(ctx -> {
            MockMvc mvc = mvc(ctx);
            call(mvc, "/a", "1.1.1.1");
            call(mvc, "/a", "2.2.2.2");
            assertThat(limiter(ctx).counts.values()).containsExactly(2L);
        });
    }

    @Test
    void excluded_paths_are_not_counted() {
        runner.withPropertyValues(ENABLED).run(ctx -> {
            call(mvc(ctx), "/actuator/probe", "1.1.1.1");
            assertThat(limiter(ctx).counts).isEmpty();
        });
        runner.withPropertyValues(ENABLED, "shepherd.rate-limit.global.exclude-paths=/worker/**").run(ctx -> {
            call(mvc(ctx), "/worker/claim", "1.1.1.1");
            assertThat(limiter(ctx).counts).isEmpty();
        });
    }

    /** SSE、Callable 等异步接口结束时会再分发一次，/error 转发同理，都不是新的请求。 */
    @Test
    void redispatches_are_not_counted_again() {
        runner.withPropertyValues(ENABLED).run(ctx -> {
            for (DispatcherType type : List.of(DispatcherType.ASYNC, DispatcherType.ERROR)) {
                mvc(ctx).perform(get("/a").with(r -> {
                    r.setDispatcherType(type);
                    return r;
                }));
            }
            assertThat(limiter(ctx).counts).isEmpty();
        });
    }

    /** 全局限流覆盖所有接口，Redis 抖动时若跟着报错，等于把整个系统一起拖垮。 */
    @Test
    void limiter_failure_lets_the_request_through() {
        withoutLimiter.withBean(RateLimiter.class, () -> (key, window) -> {
            throw new IllegalStateException("redis down");
        }).withPropertyValues(ENABLED).run(ctx -> expectPassed(call(mvc(ctx), "/a", "1.1.1.1")));
    }

    @Test
    void key_prefix_isolates_applications_sharing_one_redis() {
        runner.withPropertyValues(ENABLED, "shepherd.rate-limit.global.key-prefix=app1:").run(ctx -> {
            call(mvc(ctx), "/a", "1.1.1.1");
            assertThat(limiter(ctx).counts.keySet()).singleElement().asString().startsWith("app1:");
        });
    }

    /** 显式开启却没有 RateLimiter 时静默跳过，使用方会误以为有防护。 */
    @Test
    void enabled_without_a_rate_limiter_fails_startup() {
        withoutLimiter.withPropertyValues(ENABLED).run(ctx ->
                assertThat(ctx).getFailure().rootCause().hasMessageContaining("shepherd.rate-limit.global.enabled"));
    }

    @Test
    void invalid_settings_fail_startup() {
        for (String invalid : List.of("count=0", "period=0s", "dimension=key")) {
            runner.withPropertyValues(ENABLED, "shepherd.rate-limit.global." + invalid).run(ctx ->
                    assertThat(ctx).getFailure().rootCause().hasMessageContaining(
                            "shepherd.rate-limit.global." + invalid.substring(0, invalid.indexOf('='))));
        }
    }

    /** starter-web 不带 Spring Security，默认的 USER 维度也必须能用。 */
    @Test
    void works_without_spring_security_on_the_classpath() {
        runner.withClassLoader(new FilteredClassLoader("org.springframework.security"))
              .withPropertyValues(ENABLED)
              .run(ctx -> {
                  MockMvcBuilders.webAppContextSetup(ctx).build()
                          .perform(get("/a").with(r -> {
                              r.setRemoteAddr("1.1.1.1");
                              return r;
                          }));
                  assertThat(limiter(ctx).counts.keySet()).singleElement().asString().endsWith(":ip:1.1.1.1");
              });
    }

    /** 漏注册不会有任何报错，只会永远不生效。 */
    @Test
    void is_registered_in_auto_configuration_imports() {
        assertThat(org.springframework.boot.context.annotation.ImportCandidates.load(
                org.springframework.boot.autoconfigure.AutoConfiguration.class, getClass().getClassLoader()))
                .contains(ShepherdGlobalRateLimitAutoConfiguration.class.getName());
    }

    private static FakeLimiter limiter(WebApplicationContext ctx) {
        return (FakeLimiter) ctx.getBean(RateLimiter.class);
    }

    private static void login(long userId, String jti) {
        authenticate(new UsernamePasswordAuthenticationToken(
                new LoginUser(userId, "alice", List.of(), jti), null, List.of()));
    }

    private static void authenticate(Authentication auth) {
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    /** 带上真实安全链里包装 request 的那个过滤器，用户身份才和线上走同一条路。 */
    private static MockMvc mvc(WebApplicationContext ctx) throws Exception {
        SecurityContextHolderAwareRequestFilter filter = new SecurityContextHolderAwareRequestFilter();
        filter.afterPropertiesSet();
        return MockMvcBuilders.webAppContextSetup(ctx).addFilters(filter).build();
    }

    private static ResultActions call(MockMvc mvc, String path, String ip) throws Exception {
        return mvc.perform(get(path).with(r -> {
            r.setRemoteAddr(ip);
            return r;
        }));
    }

    private static void expectPassed(ResultActions result) throws Exception {
        result.andExpect(jsonPath("$.code").value(0));
    }
}
