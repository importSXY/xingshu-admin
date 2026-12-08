package com.xingshu.mcp.admin.auth;

import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.ErrorCode;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;

/**
 * 平台会话 JWT（HS256）：载荷 userId/email/roles/exp，8h 有效 + 滑动续期。
 */
@Slf4j
@Component
public class JwtTokenProvider {

    private final SecretKey key;
    private final Duration ttl;

    public JwtTokenProvider(JwtProperties props) {
        String secret = props.getSecret();
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException(
                    "xingshu.jwt.secret 未配置：本地开发请使用 dev profile（默认），"
                            + "生产环境请注入 JWT_SECRET（openssl rand -base64 32）");
        }
        byte[] secretBytes = secret.getBytes(StandardCharsets.UTF_8);
        if (secretBytes.length < 32) {
            throw new IllegalStateException(
                    "xingshu.jwt.secret 长度不足 32 字节，无法满足 HS256 安全要求（请注入 >=32 字节的 JWT_SECRET）");
        }
        this.key = Keys.hmacShaKeyFor(secretBytes);
        this.ttl = Duration.ofHours(props.getTtlHours());
    }

    public String generate(Long userId, String email, List<String> roles) {
        Instant now = Instant.now();
        return Jwts.builder()
                .subject(email)
                .claim("userId", userId)
                .claim("email", email)
                .claim("roles", roles)
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plus(ttl)))
                .signWith(key, Jwts.SIG.HS256)
                .compact();
    }

    /** 解析并校验签名与过期时间；失败抛 1001。 */
    public Claims parse(String token) {
        try {
            return Jwts.parser().verifyWith(key).build()
                    .parseSignedClaims(token).getPayload();
        } catch (JwtException | IllegalArgumentException e) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
    }

    /** 剩余存活毫秒（用于滑动续期判断）。 */
    public long remainingMillis(Claims claims) {
        return claims.getExpiration().getTime() - System.currentTimeMillis();
    }

    /** TTL 一半以下时滑动续期。 */
    public boolean shouldRenew(Claims claims) {
        return remainingMillis(claims) < ttl.toMillis() / 2;
    }

    @SuppressWarnings("unchecked")
    public CurrentUser toCurrentUser(Claims claims) {
        Long userId = claims.get("userId", Number.class).longValue();
        String email = claims.get("email", String.class);
        List<String> roles = claims.get("roles", List.class);
        return new CurrentUser(userId, email, roles == null ? List.of() : roles);
    }
}
