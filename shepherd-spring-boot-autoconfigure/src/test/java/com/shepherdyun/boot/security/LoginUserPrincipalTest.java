package com.shepherdyun.boot.security;

import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LoginUserPrincipalTest {

    /**
     * 限流、防重、Excel 任务归属都用 auth.getName() 区分用户。LoginUser 不实现 Principal 时，
     * 它回落到 record 的 toString()：里面有 jti，刷新一次 token 就变成「另一个用户」，
     * 用户名与 attributes 还会明文进 Redis key。
     */
    @Test
    void authentication_name_is_the_user_id_and_survives_token_rotation() {
        assertThat(nameOf(new LoginUser(7L, "alice", List.of("ADMIN"), "jti-1"))).isEqualTo("7");
        assertThat(nameOf(new LoginUser(7L, "alice", List.of("ADMIN"), "jti-2"))).isEqualTo("7");
    }

    private static String nameOf(LoginUser user) {
        return new UsernamePasswordAuthenticationToken(user, null, List.of()).getName();
    }
}
