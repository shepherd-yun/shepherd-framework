package com.shepherdyun.boot.autoconfigure;

import com.shepherdyun.boot.web.ratelimit.GlobalRateLimitInterceptor;
import com.shepherdyun.boot.web.ratelimit.RateLimiter;
import com.shepherdyun.boot.web.ratelimit.ShepherdRateLimitProperties;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 全局限流的装配，默认关闭。
 *
 * <p>与 {@link ShepherdRateLimitAutoConfiguration} 分开：那边缺 AOP 或 Redis 时整个类静默跳过，
 * 而这里是使用方显式开启的，静默跳过会让人误以为有防护，所以缺 {@link RateLimiter} 时启动失败。
 */
@AutoConfiguration(after = ShepherdRateLimitAutoConfiguration.class)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnClass(WebMvcConfigurer.class)
@ConditionalOnProperty(prefix = "shepherd.rate-limit.global", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(ShepherdRateLimitProperties.class)
public class ShepherdGlobalRateLimitAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(RateLimiter.class)
    public RateLimiter missingRateLimiter() {
        throw new IllegalStateException("""
                shepherd.rate-limit.global.enabled=true，但容器里没有 RateLimiter。请任选其一：
                  1. 引入 shepherd-spring-boot-starter-web（自带 AOP 与 Redis）并配置 spring.data.redis.*；
                  2. 自行声明一个 RateLimiter Bean；
                  3. 设 shepherd.rate-limit.global.enabled=false 关闭全局限流。""");
    }

    @Bean
    @ConditionalOnMissingBean
    public GlobalRateLimitInterceptor globalRateLimitInterceptor(RateLimiter limiter,
                                                                 ShepherdRateLimitProperties properties) {
        return new GlobalRateLimitInterceptor(limiter, properties.getGlobal());
    }

    /** 排在最前：超限的请求不该再执行下游拦截器里的查库等操作。 */
    @Bean
    @ConditionalOnMissingBean(name = "globalRateLimitConfigurer")
    public WebMvcConfigurer globalRateLimitConfigurer(GlobalRateLimitInterceptor interceptor,
                                                      ShepherdRateLimitProperties properties) {
        return new WebMvcConfigurer() {
            @Override
            public void addInterceptors(InterceptorRegistry registry) {
                registry.addInterceptor(interceptor)
                        .excludePathPatterns(properties.getGlobal().getExcludePaths())
                        .order(Ordered.HIGHEST_PRECEDENCE);
            }
        };
    }
}
