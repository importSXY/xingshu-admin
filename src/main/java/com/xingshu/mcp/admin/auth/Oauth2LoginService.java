package com.xingshu.mcp.admin.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xingshu.mcp.admin.auth.dto.LoginResponse;
import com.xingshu.mcp.admin.auth.entity.IdentityProvider;
import com.xingshu.mcp.admin.auth.identity.ExternalIdentity;
import com.xingshu.mcp.admin.auth.identity.Oauth2Config;
import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.ErrorCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * OAuth2 单点登录（授权码模式，无发现文档、无 id_token / JWKS）。
 * authorize(appid, redirect_uri) → 回调 code → accessToken(code, appid, client_secret)
 * 换文本 access_token → profile(access_token) 取用户信息 → ticket 换平台会话。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class Oauth2LoginService {

    private static final long STATE_TTL_MS = 5 * 60_000L;

    private final IdentityProviderConfigSupport configSupport;
    private final IdentityResolver identityResolver;
    private final OidcLoginService oidcLoginService;
    private final ObjectMapper objectMapper;

    private final SecureRandom random = new SecureRandom();
    private final Map<String, PendingState> states = new ConcurrentHashMap<>();

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    public String buildAuthorizeUrl(IdentityProvider provider, String redirectUri, String loginPageUrl) {
        Oauth2Config cfg = configSupport.oauth2Config(provider);
        validateForLogin(cfg);
        cleanupExpired();
        String state = randomToken(32);
        states.put(state, new PendingState(provider.getId(), System.currentTimeMillis() + STATE_TTL_MS, loginPageUrl));
        Map<String, String> params = new LinkedHashMap<>();
        params.put("appid", cfg.getClientId());
        params.put("redirect_uri", redirectUri);
        params.put("state", state);
        if (StringUtils.hasText(cfg.getScope())) {
            params.put("scope", cfg.getScope().trim());
        }
        return appendQuery(cfg.getAuthorizationEndpoint(), params);
    }

    /** 回调阶段读取发起授权时记录的前端登录页地址，避免未配置 AUTH_LOGIN_PAGE_URL 时跳回后端端口。 */
    public String loginPageUrlFromState(Long providerId, String state) {
        cleanupExpired();
        long now = System.currentTimeMillis();
        if (StringUtils.hasText(state)) {
            PendingState pending = states.get(state.trim());
            if (pending != null && pending.expiresAt() >= now && providerId.equals(pending.providerId())) {
                return pending.loginPageUrl();
            }
        }
        PendingState latest = null;
        for (PendingState p : states.values()) {
            if (providerId.equals(p.providerId()) && p.expiresAt() >= now) {
                if (latest == null || p.expiresAt() > latest.expiresAt()) {
                    latest = p;
                }
            }
        }
        return latest == null ? null : latest.loginPageUrl();
    }

    public String handleCallback(IdentityProvider provider, String code, String state) {
        if (!StringUtils.hasText(code)) {
            throw new BizException(ErrorCode.AUTH_EXTERNAL_LOGIN_FAILED, "公司 SSO 回调缺少 code");
        }
        validateState(provider, state);
        Oauth2Config cfg = configSupport.oauth2Config(provider);
        validateForLogin(cfg);
        String accessToken = fetchAccessToken(cfg, code.trim());
        JsonNode profile = fetchProfile(cfg, accessToken);
        ExternalIdentity ext = extractIdentity(profile, cfg);
        LoginResponse login = identityResolver.login(provider, ext, configSupport.oauth2Policy(cfg));
        log.info("公司 SSO 登录成功: provider={}, subject={}", provider.getCode(), ext.externalId());
        return oidcLoginService.issueTicket(login);
    }

    private void validateForLogin(Oauth2Config cfg) {
        List<String> missing = new ArrayList<>();
        if (!StringUtils.hasText(cfg.getClientId())) {
            missing.add("AppID(clientId)");
        }
        if (!StringUtils.hasText(cfg.getAuthorizationEndpoint())) {
            missing.add("授权端点(authorizationEndpoint)");
        }
        if (!StringUtils.hasText(cfg.getTokenEndpoint())) {
            missing.add("令牌端点(tokenEndpoint)");
        }
        if (!StringUtils.hasText(cfg.getProfileEndpoint())) {
            missing.add("用户信息端点(profileEndpoint)");
        }
        if (!missing.isEmpty()) {
            throw new BizException(ErrorCode.VALIDATION_ERROR,
                    "公司 SSO 配置不完整，缺少：" + String.join("、", missing));
        }
    }

    private void validateState(IdentityProvider provider, String state) {
        cleanupExpired();
        long now = System.currentTimeMillis();
        if (StringUtils.hasText(state)) {
            PendingState pending = states.remove(state.trim());
            if (pending == null || pending.expiresAt() < now || !provider.getId().equals(pending.providerId())) {
                throw new BizException(ErrorCode.AUTH_STATE_INVALID);
            }
            return;
        }
        // 部分自定义 IdP 不回传 state：按 provider 消费最近一笔未过期会话
        String matched = null;
        for (Map.Entry<String, PendingState> e : states.entrySet()) {
            PendingState p = e.getValue();
            if (provider.getId().equals(p.providerId()) && p.expiresAt() >= now) {
                matched = e.getKey();
                break;
            }
        }
        if (matched == null || states.remove(matched) == null) {
            throw new BizException(ErrorCode.AUTH_STATE_INVALID);
        }
    }

    private void cleanupExpired() {
        long now = System.currentTimeMillis();
        states.entrySet().removeIf(e -> e.getValue().expiresAt() < now);
    }

    /** 换取 access_token：按文档 GET query 优先，失败再尝试 POST form 兜底。 */
    private String fetchAccessToken(Oauth2Config cfg, String code) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("code", code);
        params.put("appid", cfg.getClientId());
        if (StringUtils.hasText(cfg.getClientSecret())) {
            params.put("client_secret", cfg.getClientSecret());
        }
        List<String> errors = new ArrayList<>();
        try {
            HttpResponse<String> resp = httpGet(appendQuery(cfg.getTokenEndpoint(), params));
            String token = isOk(resp) ? parseTokenBody(resp.body()) : null;
            if (StringUtils.hasText(token)) {
                return token;
            }
            errors.add("GET HTTP " + resp.statusCode() + ": " + snippet(resp.body()));
        } catch (Exception e) {
            errors.add("GET: " + e.getMessage());
        }
        try {
            HttpResponse<String> resp = postForm(cfg.getTokenEndpoint(), params);
            String token = isOk(resp) ? parseTokenBody(resp.body()) : null;
            if (StringUtils.hasText(token)) {
                return token;
            }
            errors.add("POST HTTP " + resp.statusCode() + ": " + snippet(resp.body()));
        } catch (Exception e) {
            errors.add("POST: " + e.getMessage());
        }
        throw new BizException(ErrorCode.AUTH_EXTERNAL_LOGIN_FAILED,
                "换取 access_token 失败（" + String.join("；", errors) + "）");
    }

    private JsonNode fetchProfile(Oauth2Config cfg, String accessToken) {
        Map<String, String> params = Map.of("access_token", accessToken);
        HttpResponse<String> resp;
        if ("POST".equalsIgnoreCase(cfg.getUserInfoMethod())) {
            try {
                resp = postForm(cfg.getProfileEndpoint(), params);
            } catch (Exception e) {
                throw new BizException(ErrorCode.AUTH_EXTERNAL_LOGIN_FAILED,
                        "获取用户信息失败: " + e.getMessage());
            }
        } else {
            resp = httpGet(appendQuery(cfg.getProfileEndpoint(), params));
        }
        if (!isOk(resp)) {
            throw new BizException(ErrorCode.AUTH_EXTERNAL_LOGIN_FAILED,
                    "获取用户信息失败，HTTP " + resp.statusCode() + ": " + snippet(resp.body()));
        }
        String trimmed = stripBom(resp.body()).trim();
        try {
            JsonNode json = objectMapper.readTree(trimmed);
            if (json == null || !json.isObject()) {
                throw new BizException(ErrorCode.AUTH_EXTERNAL_LOGIN_FAILED,
                        "用户信息接口返回的不是 JSON 对象: " + snippet(trimmed));
            }
            String prefix = cfg.getUserInfoDataPrefix();
            if (StringUtils.hasText(prefix) && json.has(prefix.trim()) && json.get(prefix.trim()).isObject()) {
                return json.get(prefix.trim());
            }
            return json;
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(ErrorCode.AUTH_EXTERNAL_LOGIN_FAILED,
                    "用户信息接口返回的不是合法 JSON: " + snippet(trimmed));
        }
    }

    /** 解析 access_token=xxx&expires=xxx（兼容 JSON 响应）。 */
    private String parseTokenBody(String body) {
        String text = stripBom(body).trim();
        if (!StringUtils.hasText(text)) {
            return null;
        }
        if (text.startsWith("{")) {
            try {
                return text(objectMapper.readTree(text), "access_token");
            } catch (Exception ignored) {
                // fall through
            }
        }
        if (text.startsWith("?") || text.startsWith("&")) {
            text = text.substring(1);
        }
        for (String pair : text.split("[&\r\n]+")) {
            int idx = pair.indexOf('=');
            if (idx <= 0) {
                continue;
            }
            String key = URLDecoder.decode(pair.substring(0, idx).trim(), StandardCharsets.UTF_8);
            if ("access_token".equals(key)) {
                String value = pair.substring(idx + 1).trim();
                try {
                    return URLDecoder.decode(value, StandardCharsets.UTF_8);
                } catch (Exception e) {
                    return value;
                }
            }
        }
        return null;
    }

    private ExternalIdentity extractIdentity(JsonNode profile, Oauth2Config cfg) {
        String externalId = firstNonBlank(text(profile, cfg.getExternalIdClaim()),
                text(profile, "empId"), text(profile, "email"), text(profile, "empName"));
        if (!StringUtils.hasText(externalId)) {
            throw new BizException(ErrorCode.AUTH_EXTERNAL_LOGIN_FAILED,
                    "公司 SSO 用户信息缺少唯一标识（" + cfg.getExternalIdClaim() + "/empId/email），响应: "
                            + snippet(profile.toString()));
        }
        String email = text(profile, cfg.getEmailClaim());
        if (!StringUtils.hasText(email)) {
            email = text(profile, "email");
        }
        String username = text(profile, cfg.getUsernameClaim());
        if (!StringUtils.hasText(username)) {
            username = StringUtils.hasText(email) ? email : externalId;
        }
        String name = firstNonBlank(text(profile, cfg.getNameClaim()),
                text(profile, "empName"), text(profile, "name"), username);
        return new ExternalIdentity(externalId.trim(), username.trim(),
                StringUtils.hasText(email) ? email.trim() : null, name.trim());
    }

    private String firstNonBlank(String... values) {
        for (String v : values) {
            if (StringUtils.hasText(v)) {
                return v;
            }
        }
        return "";
    }

    private String text(JsonNode node, String field) {
        if (node == null || !StringUtils.hasText(field)) {
            return "";
        }
        JsonNode v = node.get(field);
        return v == null || v.isNull() ? "" : v.asText("");
    }

    private boolean isOk(HttpResponse<String> resp) {
        return resp.statusCode() >= 200 && resp.statusCode() < 300;
    }

    private String stripBom(String body) {
        if (body == null) {
            return "";
        }
        return body.startsWith("\uFEFF") ? body.substring(1) : body;
    }

    private String snippet(String body) {
        if (!StringUtils.hasText(body)) {
            return "<空响应>";
        }
        String oneLine = body.replaceAll("\\s+", " ").trim();
        return oneLine.length() > 140 ? oneLine.substring(0, 140) + "…" : oneLine;
    }

    private String appendQuery(String base, Map<String, String> params) {
        String query = params.entrySet().stream()
                .filter(e -> e.getValue() != null)
                .map(e -> enc(e.getKey()) + "=" + enc(e.getValue()))
                .collect(Collectors.joining("&"));
        return base + (base.contains("?") ? "&" : "?") + query;
    }

    private String encodeForm(Map<String, String> params) {
        return params.entrySet().stream()
                .filter(e -> e.getValue() != null)
                .map(e -> enc(e.getKey()) + "=" + enc(e.getValue()))
                .collect(Collectors.joining("&"));
    }

    private String enc(String v) {
        return URLEncoder.encode(v, StandardCharsets.UTF_8);
    }

    private HttpResponse<String> httpGet(String url) {
        try {
            String target = url;
            for (int hop = 0; hop <= 3; hop++) {
                HttpRequest req = HttpRequest.newBuilder(URI.create(target))
                        .timeout(Duration.ofSeconds(10))
                        .header("Accept", "application/json, text/plain, */*")
                        .GET()
                        .build();
                HttpResponse<String> resp = httpClient.send(req,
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
            throw new BizException(ErrorCode.AUTH_EXTERNAL_LOGIN_FAILED, "公司 SSO 端点重定向次数过多: " + url);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException(ErrorCode.AUTH_EXTERNAL_LOGIN_FAILED, "公司 SSO 请求被中断");
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(ErrorCode.AUTH_EXTERNAL_LOGIN_FAILED, "无法访问公司 SSO 端点: " + e.getMessage());
        }
    }

    private HttpResponse<String> postForm(String url, Map<String, String> params) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(10))
                .header("Accept", "application/json, text/plain, */*")
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(encodeForm(params), StandardCharsets.UTF_8))
                .build();
        return httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private String randomToken(int bytes) {
        byte[] buf = new byte[bytes];
        random.nextBytes(buf);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(buf);
    }

    private record PendingState(Long providerId, long expiresAt, String loginPageUrl) {
    }
}
