package com.xingshu.mcp.admin.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.ErrorCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.http.HttpClient;
import java.time.Duration;

/**
 * 搜狐 SSO 客户端（OAuth2.0 授权码变体，全部 GET 接口）：
 * 1. GET {ssoUrl}/oauth2.0/accessToken?code&appid&client_secret → {access_token, expires}
 * 2. GET {ssoUrl}/oauth2.0/profile?access_token → {email, emplName, emplId, department}
 * SSO access_token 不透出前端，仅后端短时使用。
 */
@Slf4j
@Component
public class SsoClient {

    private final SsoProperties props;
    private final RestClient restClient;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public SsoClient(SsoProperties props) {
        this.props = props;
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(Duration.ofSeconds(10));
        this.restClient = RestClient.builder()
                .requestFactory(factory)
                .baseUrl(props.getBaseUrl())
                .build();
    }

    /**
     * 授权码换 SSO access_token。code 一次性、5 分钟有效。
     */
    public String exchangeAccessToken(String code) {
        String uri = UriComponentsBuilder.fromPath("/oauth2.0/accessToken")
                .queryParam("code", code)
                .queryParam("appid", props.getAppid())
                .queryParam("client_secret", props.getClientSecret())
                .build().toUriString();
        JsonNode body = get(uri);
        JsonNode data = unwrap(body);
        String accessToken = textOf(data, "access_token", "accessToken");
        if (accessToken == null) {
            log.warn("SSO accessToken 响应缺少 access_token 字段: {}", body);
            throw new BizException(ErrorCode.SSO_UPSTREAM_ERROR, "SSO 返回格式异常");
        }
        return accessToken;
    }

    /**
     * access_token 换取用户资料。
     */
    public SsoProfile fetchProfile(String accessToken) {
        String uri = UriComponentsBuilder.fromPath("/oauth2.0/profile")
                .queryParam("access_token", accessToken)
                .build().toUriString();
        JsonNode body = get(uri);
        JsonNode data = unwrap(body);
        String email = textOf(data, "email", "mail");
        if (email == null || email.isBlank()) {
            log.warn("SSO profile 响应缺少 email 字段: {}", body);
            throw new BizException(ErrorCode.SSO_UPSTREAM_ERROR, "SSO 用户信息缺少 email");
        }
        return new SsoProfile(
                email,
                textOf(data, "emplName", "name"),
                textOf(data, "emplId", "emplid", "employeeId"),
                textOf(data, "department", "dept"));
    }

    private JsonNode get(String uri) {
        try {
            String raw = restClient.get().uri(uri).retrieve().body(String.class);
            return objectMapper.readTree(raw);
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(ErrorCode.SSO_UPSTREAM_ERROR, "SSO 调用失败: " + e.getMessage());
        }
    }

    /** 兼容 SSO 包裹 {code/data} 结构：含 data 字段则取其内容。 */
    private JsonNode unwrap(JsonNode body) {
        if (body != null && body.has("data") && body.get("data").isObject()) {
            return body.get("data");
        }
        return body;
    }

    /** 缺省按第一个命中的字段取值。 */
    private String textOf(JsonNode node, String... fields) {
        for (String f : fields) {
            if (node != null && node.hasNonNull(f)) {
                return node.get(f).asText();
            }
        }
        return null;
    }

    /**
     * SSO 用户资料。
     */
    public record SsoProfile(String email, String emplName, String emplId, String department) {
    }
}
