package com.xingshu.mcp.admin.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JWSVerifier;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.xingshu.mcp.admin.auth.dto.LoginResponse;
import com.xingshu.mcp.admin.auth.entity.IdentityProvider;
import com.xingshu.mcp.admin.auth.identity.ExternalIdentity;
import com.xingshu.mcp.admin.auth.identity.OidcConfig;
import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.ErrorCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * OIDC 授权码登录：authorize 生成 state/nonce/PKCE → callback 换取并校验 id_token →
 * 解析外部身份 → 一次性 ticket 供前端换取平台 JWT。
 *
 * <p>身份源由页面动态配置，故不采用静态 oauth2Login 注册；id_token 通过 Nimbus JOSE+JWT
 * 使用身份源 JWKS 验签（RS256/ES256 等）。state 与 ticket 为短期内存存储，单实例可用，
 * 多实例部署需配合会话粘滞或后续迁移至 Redis。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OidcLoginService {

    private static final long STATE_TTL_MS = 5 * 60_000L;
    private static final long TICKET_TTL_MS = 60_000L;
    private static final long JWKS_CACHE_MS = 10 * 60_000L;
    private static final long CLOCK_SKEW_MS = 60_000L;

    private final IdentityProviderConfigSupport configSupport;
    private final IdentityResolver identityResolver;
    private final ObjectMapper objectMapper;

    private final SecureRandom random = new SecureRandom();
    private final Map<String, PendingState> states = new ConcurrentHashMap<>();
    private final Map<String, Ticket> tickets = new ConcurrentHashMap<>();
    private final Map<String, JwksCache> jwksCache = new ConcurrentHashMap<>();

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    /** 生成 IdP 授权地址并登记 state/nonce/PKCE。 */
    public String buildAuthorizeUrl(IdentityProvider provider, String redirectUri) {
        OidcConfig cfg = enrich(configSupport.oidcConfig(provider));
        validateForLogin(cfg);
        cleanupExpired();
        String state = randomToken(32);
        String nonce = randomToken(24);
        String verifier = randomToken(48);
        states.put(state, new PendingState(provider.getId(), nonce, verifier,
                System.currentTimeMillis() + STATE_TTL_MS));
        String challenge = pkceChallenge(verifier);
        String scope = String.join(" ", cfg.getScopes() == null || cfg.getScopes().isEmpty()
                ? List.of("openid") : cfg.getScopes());
        Map<String, String> params = new LinkedHashMap<>();
        params.put("response_type", "code");
        params.put("client_id", cfg.getClientId());
        params.put("redirect_uri", redirectUri);
        params.put("scope", scope);
        params.put("state", state);
        params.put("nonce", nonce);
        params.put("code_challenge", challenge);
        params.put("code_challenge_method", "S256");
        String base = cfg.getAuthorizationEndpoint();
        String query = params.entrySet().stream()
                .map(e -> enc(e.getKey()) + "=" + enc(e.getValue()))
                .collect(Collectors.joining("&"));
        return base + (base.contains("?") ? "&" : "?") + query;
    }

    /**
     * 处理回调：校验 state、换取 token、验证 id_token、解析并登录用户。
     *
     * @return 一次性 ticket
     */
    public String handleCallback(IdentityProvider provider, String code, String state, String redirectUri) {
        if (!StringUtils.hasText(code) || !StringUtils.hasText(state)) {
            throw new BizException(ErrorCode.AUTH_STATE_INVALID);
        }
        cleanupExpired();
        PendingState pending = states.remove(state);
        if (pending == null || pending.expiresAt() < System.currentTimeMillis()
                || !provider.getId().equals(pending.providerId())) {
            throw new BizException(ErrorCode.AUTH_STATE_INVALID);
        }
        OidcConfig cfg = enrich(configSupport.oidcConfig(provider));
        validateForLogin(cfg);
        Map<String, String> form = new LinkedHashMap<>();
        form.put("grant_type", "authorization_code");
        form.put("code", code);
        form.put("redirect_uri", redirectUri);
        form.put("client_id", cfg.getClientId());
        if (StringUtils.hasText(cfg.getClientSecret())) {
            form.put("client_secret", cfg.getClientSecret());
        }
        form.put("code_verifier", pending.codeVerifier());
        JsonNode tokenResp = postForm(cfg.getTokenEndpoint(), form, "换取 token 失败");
        String idToken = text(tokenResp, "id_token");
        if (!StringUtils.hasText(idToken)) {
            throw new BizException(ErrorCode.AUTH_EXTERNAL_LOGIN_FAILED, "IdP 未返回 id_token，请确认 scope 包含 openid");
        }
        String accessToken = text(tokenResp, "access_token");
        JWTClaimsSet claims = verifyIdToken(idToken, cfg, pending.nonce());
        ExternalIdentity ext = extractIdentity(claims, cfg, accessToken);
        LoginResponse login = identityResolver.login(provider, ext, configSupport.oidcPolicy(cfg));
        String ticket = issueTicket(login);
        log.info("OIDC 登录成功: provider={}, subject={}", provider.getCode(), ext.externalId());
        return ticket;
    }

    /** 登记一次性 ticket（供 OIDC / 自定义 OAuth2 回调共用）。 */
    public String issueTicket(LoginResponse login) {
        cleanupExpired();
        String ticket = randomToken(32);
        tickets.put(ticket, new Ticket(login, System.currentTimeMillis() + TICKET_TTL_MS));
        return ticket;
    }

    /** ticket 一次性换取平台会话。 */
    public LoginResponse exchange(String ticket) {
        if (!StringUtils.hasText(ticket)) {
            throw new BizException(ErrorCode.AUTH_TICKET_INVALID);
        }
        cleanupExpired();
        Ticket entry = tickets.remove(ticket);
        if (entry == null || entry.expiresAt() < System.currentTimeMillis()) {
            throw new BizException(ErrorCode.AUTH_TICKET_INVALID);
        }
        return entry.response();
    }

    public OidcConfig enrichedConfig(IdentityProvider provider) {
        return enrich(configSupport.oidcConfig(provider));
    }

    private void validateForLogin(OidcConfig cfg) {
        List<String> missing = new ArrayList<>();
        if (!StringUtils.hasText(cfg.getClientId())) {
            missing.add("clientId");
        }
        if (!StringUtils.hasText(cfg.getAuthorizationEndpoint())) {
            missing.add("授权端点(authorizationEndpoint)");
        }
        if (!StringUtils.hasText(cfg.getTokenEndpoint())) {
            missing.add("令牌端点(tokenEndpoint)");
        }
        if (!StringUtils.hasText(cfg.getJwksEndpoint())) {
            missing.add("JWKS 端点(jwksEndpoint)");
        }
        if (!missing.isEmpty()) {
            String hint = StringUtils.hasText(cfg.getIssuer())
                    ? "（已配置 issuer=" + normalizeIssuer(cfg.getIssuer()) + "，请确认发现文档包含上述端点）"
                    : "（未配置 issuer，需手动填写完整端点）";
            throw new BizException(ErrorCode.VALIDATION_ERROR,
                    "OIDC 配置不完整，缺少：" + String.join("、", missing) + hint);
        }
    }

    /** issuer 存在但端点配置不完整时自动拉取发现文档补齐；发现失败直接透出原因，避免误报配置缺失。 */
    private OidcConfig enrich(OidcConfig cfg) {
        if (!StringUtils.hasText(cfg.getIssuer())) {
            return cfg;
        }
        boolean endpointsComplete = StringUtils.hasText(cfg.getAuthorizationEndpoint())
                && StringUtils.hasText(cfg.getTokenEndpoint())
                && StringUtils.hasText(cfg.getJwksEndpoint());
        if (endpointsComplete) {
            return cfg;
        }
        String issuer = normalizeIssuer(cfg.getIssuer());
        try {
            JsonNode d = fetchDiscovery(issuer);
            String returnedIssuer = text(d, "issuer");
            if (StringUtils.hasText(returnedIssuer) && !normalizeIssuer(returnedIssuer).equals(issuer)) {
                throw new BizException(ErrorCode.AUTH_EXTERNAL_LOGIN_FAILED,
                        "OIDC 发现文档 issuer 与配置不一致（配置: " + issuer + "，返回: " + returnedIssuer + "）");
            }
            if (!StringUtils.hasText(cfg.getAuthorizationEndpoint())) {
                cfg.setAuthorizationEndpoint(text(d, "authorization_endpoint"));
            }
            if (!StringUtils.hasText(cfg.getTokenEndpoint())) {
                cfg.setTokenEndpoint(text(d, "token_endpoint"));
            }
            if (!StringUtils.hasText(cfg.getJwksEndpoint())) {
                cfg.setJwksEndpoint(text(d, "jwks_uri"));
            }
            if (!StringUtils.hasText(cfg.getUserinfoEndpoint())) {
                cfg.setUserinfoEndpoint(text(d, "userinfo_endpoint"));
            }
        } catch (BizException e) {
            log.warn("OIDC 发现文档拉取失败: issuer={}, reason={}", issuer, e.getMessage());
            throw e;
        } catch (Exception e) {
            log.warn("OIDC 发现文档拉取失败: issuer={}, reason={}", issuer, e.getMessage());
            throw new BizException(ErrorCode.AUTH_EXTERNAL_LOGIN_FAILED,
                    "OIDC 发现文档拉取失败（issuer=" + issuer + "）: " + e.getMessage());
        }
        return cfg;
    }

    private JsonNode fetchDiscovery(String issuer) {
        String url = normalizeIssuer(issuer) + "/.well-known/openid-configuration";
        HttpResponse<String> resp = httpGet(url);
        int status = resp.statusCode();
        String contentType = resp.headers().firstValue("Content-Type").orElse("未知");
        String body = resp.body() == null ? "" : resp.body();
        if (status >= 400 || status < 200) {
            throw new BizException(ErrorCode.AUTH_PROVIDER_TEST_FAILED,
                    "发现文档请求失败，状态码 " + status + ": " + url);
        }
        if (!StringUtils.hasText(body)) {
            throw new BizException(ErrorCode.AUTH_PROVIDER_TEST_FAILED,
                    "发现文档响应为空（HTTP " + status + ", Content-Type: " + contentType + ", URL: " + url + "）");
        }
        String trimmed = stripBom(body).trim();
        JsonNode node;
        try {
            node = objectMapper.readTree(trimmed);
        } catch (Exception e) {
            String snippet = snippet(trimmed);
            log.warn("OIDC 发现文档不是合法 JSON: url={}, status={}, contentType={}, body={}",
                    url, status, contentType, snippet);
            String hint = trimmed.startsWith("<")
                    ? "返回内容像 HTML/XML 页面，请检查 Issuer 是否为 IdP 根地址（不要填控制台/登录页地址），且该地址支持 /.well-known/openid-configuration"
                    : "请检查 Issuer 地址是否正确、响应是否为 JSON";
            throw new BizException(ErrorCode.AUTH_PROVIDER_TEST_FAILED,
                    "发现文档不是合法 JSON（HTTP " + status + ", Content-Type: " + contentType
                            + ", URL: " + url + "，响应片段: " + snippet + "）：" + hint);
        }
        if (node == null || !node.isObject()) {
            throw new BizException(ErrorCode.AUTH_PROVIDER_TEST_FAILED,
                    "发现文档不是 JSON 对象（HTTP " + status + ", Content-Type: " + contentType
                            + ", URL: " + url + "）");
        }
        return node;
    }

    private String stripBom(String body) {
        return body.startsWith("\uFEFF") ? body.substring(1) : body;
    }

    private String snippet(String body) {
        String oneLine = body.replaceAll("\\s+", " ").trim();
        return oneLine.length() > 140 ? oneLine.substring(0, 140) + "…" : oneLine;
    }

    private HttpRequest.Builder requestBuilder(String url) {
        return HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(10))
                .header("Accept", "application/json");
    }

    private HttpResponse<String> httpGet(String url) {
        try {
            String target = url;
            for (int hop = 0; hop <= 3; hop++) {
                HttpResponse<String> resp = httpClient.send(requestBuilder(target).GET().build(),
                        HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                int status = resp.statusCode();
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    String location = resp.headers().firstValue("Location").orElse(null);
                    if (!StringUtils.hasText(location)) {
                        return resp;
                    }
                    target = URI.create(target).resolve(location.trim()).toString();
                    continue;
                }
                return resp;
            }
            throw new BizException(ErrorCode.AUTH_EXTERNAL_LOGIN_FAILED, "OIDC 端点重定向次数过多: " + url);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException(ErrorCode.AUTH_EXTERNAL_LOGIN_FAILED, "OIDC 请求被中断");
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(ErrorCode.AUTH_EXTERNAL_LOGIN_FAILED, "无法访问 OIDC 端点: " + e.getMessage());
        }
    }

    private JsonNode postForm(String url, Map<String, String> form, String action) {
        String body = form.entrySet().stream()
                .map(e -> enc(e.getKey()) + "=" + enc(e.getValue() == null ? "" : e.getValue()))
                .collect(Collectors.joining("&"));
        try {
            HttpRequest request = requestBuilder(url)
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> resp = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JsonNode json;
            try {
                json = objectMapper.readTree(resp.body());
            } catch (Exception e) {
                throw new BizException(ErrorCode.AUTH_EXTERNAL_LOGIN_FAILED,
                        action + "，IdP 返回非 JSON 响应（HTTP " + resp.statusCode() + "）");
            }
            if (resp.statusCode() >= 400 || json.has("error")) {
                String err = text(json, "error");
                String desc = text(json, "error_description");
                log.warn("OIDC token 端点返回错误: status={}, error={}, desc={}", resp.statusCode(), err, desc);
                throw new BizException(ErrorCode.AUTH_EXTERNAL_LOGIN_FAILED,
                        action + (StringUtils.hasText(err) ? "：" + err : "（HTTP " + resp.statusCode() + "）"));
            }
            return json;
        } catch (BizException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException(ErrorCode.AUTH_EXTERNAL_LOGIN_FAILED, "OIDC 请求被中断");
        } catch (Exception e) {
            throw new BizException(ErrorCode.AUTH_EXTERNAL_LOGIN_FAILED, action + ": " + e.getMessage());
        }
    }

    private JWTClaimsSet verifyIdToken(String idToken, OidcConfig cfg, String expectedNonce) {
        try {
            SignedJWT jwt = SignedJWT.parse(idToken);
            JWKSet jwkSet = loadJwks(cfg.getJwksEndpoint());
            JWK jwk = selectKey(jwkSet, jwt.getHeader().getKeyID());
            if (jwk == null) {
                // 密钥轮换：强制刷新一次 JWKS
                jwksCache.remove(cfg.getJwksEndpoint());
                jwkSet = loadJwks(cfg.getJwksEndpoint());
                jwk = selectKey(jwkSet, jwt.getHeader().getKeyID());
            }
            if (jwk == null) {
                throw new BizException(ErrorCode.AUTH_EXTERNAL_LOGIN_FAILED, "未在身份源 JWKS 中找到匹配的签名公钥");
            }
            JWSVerifier verifier = jwk instanceof RSAKey rsaKey ? new RSASSAVerifier(rsaKey)
                    : jwk instanceof ECKey ecKey ? new ECDSAVerifier(ecKey) : null;
            if (verifier == null || !jwt.verify(verifier)) {
                throw new BizException(ErrorCode.AUTH_EXTERNAL_LOGIN_FAILED, "id_token 签名校验失败");
            }
            JWTClaimsSet claims = jwt.getJWTClaimsSet();
            String issuer = claims.getIssuer();
            if (StringUtils.hasText(cfg.getIssuer())
                    && (issuer == null || !normalizeIssuer(issuer).equals(normalizeIssuer(cfg.getIssuer())))) {
                throw new BizException(ErrorCode.AUTH_EXTERNAL_LOGIN_FAILED, "id_token 签发者(iss)不匹配");
            }
            List<String> audience = claims.getAudience();
            if (audience == null || !audience.contains(cfg.getClientId())) {
                throw new BizException(ErrorCode.AUTH_EXTERNAL_LOGIN_FAILED, "id_token 受众(aud)不匹配");
            }
            long now = System.currentTimeMillis();
            Date exp = claims.getExpirationTime();
            if (exp == null || exp.getTime() < now - CLOCK_SKEW_MS) {
                throw new BizException(ErrorCode.AUTH_EXTERNAL_LOGIN_FAILED, "id_token 已过期");
            }
            Date nbf = claims.getNotBeforeTime();
            if (nbf != null && nbf.getTime() > now + CLOCK_SKEW_MS) {
                throw new BizException(ErrorCode.AUTH_EXTERNAL_LOGIN_FAILED, "id_token 尚未生效");
            }
            String nonce = claimString(claims, "nonce");
            if (!StringUtils.hasText(nonce) || !nonce.equals(expectedNonce)) {
                throw new BizException(ErrorCode.AUTH_STATE_INVALID);
            }
            return claims;
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.warn("id_token 校验异常: {}", e.getMessage());
            throw new BizException(ErrorCode.AUTH_EXTERNAL_LOGIN_FAILED, "id_token 校验失败: " + e.getMessage());
        }
    }

    private JWKSet loadJwks(String jwksEndpoint) {
        try {
            JwksCache cached = jwksCache.get(jwksEndpoint);
            long now = System.currentTimeMillis();
            if (cached != null && cached.expiresAt() > now) {
                return cached.jwkSet();
            }
            HttpResponse<String> resp = httpGet(jwksEndpoint);
            if (resp.statusCode() >= 400) {
                throw new BizException(ErrorCode.AUTH_EXTERNAL_LOGIN_FAILED,
                        "拉取 JWKS 失败，状态码 " + resp.statusCode());
            }
            JWKSet set = JWKSet.parse(resp.body());
            jwksCache.put(jwksEndpoint, new JwksCache(set, now + JWKS_CACHE_MS));
            return set;
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(ErrorCode.AUTH_EXTERNAL_LOGIN_FAILED, "解析 JWKS 失败: " + e.getMessage());
        }
    }

    private JWK selectKey(JWKSet set, String kid) {
        if (set == null || set.getKeys() == null || set.getKeys().isEmpty()) {
            return null;
        }
        if (StringUtils.hasText(kid)) {
            JWK matched = set.getKeyByKeyId(kid);
            if (matched != null) {
                return matched;
            }
        }
        return set.getKeys().stream()
                .filter(k -> k instanceof RSAKey || k instanceof ECKey)
                .findFirst()
                .orElse(null);
    }

    private ExternalIdentity extractIdentity(JWTClaimsSet claims, OidcConfig cfg, String accessToken) {
        String sub = claims.getSubject();
        if (!StringUtils.hasText(sub)) {
            throw new BizException(ErrorCode.AUTH_EXTERNAL_LOGIN_FAILED, "id_token 缺少 sub");
        }
        String username = claimString(claims, cfg.getUsernameClaim());
        String email = claimString(claims, cfg.getEmailClaim());
        String name = claimString(claims, cfg.getNameClaim());
        if ((!StringUtils.hasText(email) || !StringUtils.hasText(username))
                && StringUtils.hasText(cfg.getUserinfoEndpoint()) && StringUtils.hasText(accessToken)) {
            try {
                HttpRequest request = requestBuilder(cfg.getUserinfoEndpoint())
                        .header("Authorization", "Bearer " + accessToken)
                        .GET().build();
                HttpResponse<String> resp = httpClient.send(request,
                        HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (resp.statusCode() < 400) {
                    JsonNode info = objectMapper.readTree(resp.body());
                    if (!StringUtils.hasText(email)) {
                        email = text(info, cfg.getEmailClaim());
                    }
                    if (!StringUtils.hasText(username)) {
                        username = text(info, cfg.getUsernameClaim());
                    }
                    if (!StringUtils.hasText(name)) {
                        name = text(info, cfg.getNameClaim());
                    }
                }
            } catch (Exception e) {
                log.warn("OIDC userinfo 拉取失败（忽略）: {}", e.getMessage());
            }
        }
        if (!StringUtils.hasText(username)) {
            username = StringUtils.hasText(email) ? email : sub;
        }
        if (!StringUtils.hasText(name)) {
            name = username;
        }
        return new ExternalIdentity(sub, username.trim(),
                StringUtils.hasText(email) ? email.trim() : null, name.trim());
    }

    private String claimString(JWTClaimsSet claims, String claimName) {
        if (!StringUtils.hasText(claimName)) {
            return null;
        }
        try {
            Object value = claims.getClaim(claimName);
            return value == null ? null : String.valueOf(value);
        } catch (Exception e) {
            return null;
        }
    }

    private String text(JsonNode node, String field) {
        if (node == null || !node.has(field) || node.get(field).isNull()) {
            return null;
        }
        String value = node.get(field).asText();
        return StringUtils.hasText(value) ? value : null;
    }

    private String normalizeIssuer(String issuer) {
        String value = issuer.trim();
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        String wellKnown = "/.well-known/openid-configuration";
        if (value.endsWith(wellKnown)) {
            value = value.substring(0, value.length() - wellKnown.length());
            while (value.endsWith("/")) {
                value = value.substring(0, value.length() - 1);
            }
        }
        return value;
    }

    private String randomToken(int bytes) {
        byte[] buf = new byte[bytes];
        random.nextBytes(buf);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(buf);
    }

    private String pkceChallenge(String verifier) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(digest.digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        } catch (Exception e) {
            throw new BizException(ErrorCode.SYSTEM_ERROR, "PKCE 计算失败");
        }
    }

    private String enc(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    private void cleanupExpired() {
        long now = System.currentTimeMillis();
        states.entrySet().removeIf(e -> e.getValue().expiresAt() < now);
        tickets.entrySet().removeIf(e -> e.getValue().expiresAt() < now);
    }

    private record PendingState(Long providerId, String nonce, String codeVerifier, long expiresAt) {
    }

    private record Ticket(LoginResponse response, long expiresAt) {
    }

    private record JwksCache(JWKSet jwkSet, long expiresAt) {
    }
}
