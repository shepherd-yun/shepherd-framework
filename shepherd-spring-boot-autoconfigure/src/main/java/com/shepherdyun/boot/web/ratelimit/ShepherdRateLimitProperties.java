package com.shepherdyun.boot.web.ratelimit;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** shepherd.rate-limit.* 配置。{@code @RateLimit} 注解本身没有配置项。 */
@Data
@ConfigurationProperties(prefix = "shepherd.rate-limit")
public class ShepherdRateLimitProperties {

    private final Global global = new Global();

    @Data
    public static class Global {
        /** 开启全局限流：所有 controller 接口合计计数，与 @RateLimit 叠加生效。需要 Redis。 */
        private boolean enabled = false;
        /** 窗口内允许的最大请求数，所有接口合计。 */
        private int count = 300;
        /** 时间窗长度。 */
        private Duration period = Duration.ofMinutes(1);
        /** 计数维度：user（未登录回落 IP）、ip、global（所有人共用）。不支持 key。 */
        private RateLimit.Dimension dimension = RateLimit.Dimension.USER;
        /** 不参与全局限流的路径。注意：List 绑定是整体替换而非追加。 */
        private List<String> excludePaths = new ArrayList<>(List.of(
                "/actuator/**", "/v3/api-docs/**", "/swagger-ui/**"));
        /** Redis key 前缀。多个应用共用一个 Redis 时要各自设置，否则计数会合并。 */
        private String keyPrefix = "shepherd:rate:global:";
    }
}
