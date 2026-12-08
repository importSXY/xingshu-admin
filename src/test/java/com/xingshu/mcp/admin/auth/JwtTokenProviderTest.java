package com.xingshu.mcp.admin.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.xingshu.mcp.admin.common.BizException;
import io.jsonwebtoken.Claims;
import org.junit.jupiter.api.Test;

import java.util.List;

/**
 * 会话 JWT（HS256）契约：签发解析往返、载荷映射、续期判定、密钥强度守卫。
 */
class JwtTokenProviderTest {

    private static final String SECRET = "a-strong-random-jwt-secret-with-enough-bytes-123456";

    private JwtTokenProvider provider() {
        JwtProperties props = new JwtProperties();
        props.setSecret(SECRET);
        props.setTtlHours(8);
        return new JwtTokenProvider(props);
    }

    @Test
    void generateAndParseRoundTrip() {
        JwtTokenProvider provider = provider();

        String token = provider.generate(42L, "alice@example.com", List.of("admin", "viewer"));
        Claims claims = provider.parse(token);

        assertThat(claims.getSubject()).isEqualTo("alice@example.com");
        assertThat(claims.get("userId", Number.class).longValue()).isEqualTo(42L);
    }

    @Test
    void toCurrentUserMapsClaims() {
        JwtTokenProvider provider = provider();
        String token = provider.generate(7L, "bob@example.com", List.of("viewer"));

        CurrentUser user = provider.toCurrentUser(provider.parse(token));

        assertThat(user.userId()).isEqualTo(7L);
        assertThat(user.email()).isEqualTo("bob@example.com");
        assertThat(user.roles()).containsExactly("viewer");
    }

    @Test
    void freshTokenDoesNotNeedRenew() {
        JwtTokenProvider provider = provider();
        String token = provider.generate(1L, "a@b.c", List.of());

        assertThat(provider.shouldRenew(provider.parse(token))).isFalse();
    }

    @Test
    void rejectsTamperedToken() {
        JwtTokenProvider provider = provider();
        String token = provider.generate(1L, "a@b.c", List.of());
        String tampered = token.substring(0, token.length() - 1)
                + (token.endsWith("a") ? "b" : "a");

        assertThatThrownBy(() -> provider.parse(tampered))
                .isInstanceOf(BizException.class);
    }

    @Test
    void rejectsShortSecret() {
        JwtProperties props = new JwtProperties();
        props.setSecret("too-short");

        assertThatThrownBy(() -> new JwtTokenProvider(props))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void rejectsBlankSecret() {
        JwtProperties props = new JwtProperties();
        props.setSecret("");

        assertThatThrownBy(() -> new JwtTokenProvider(props))
                .isInstanceOf(IllegalStateException.class);
    }
}
