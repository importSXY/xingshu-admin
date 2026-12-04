package com.xingshu.mcp.admin.nacos;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.ErrorCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;

/**
 * Nacos token 管理：优先 POST {ctx}/v3/auth/login（Nacos 3 主服务），
 * 404/501 时回退 {ctx}/v1/auth/login（Nacos 1.x/2.x 及部分 3.x 分离部署）。
 * 内存缓存 + 过期前 60s 刷新；401 场景由调用方触发 forceRefresh 重试一次。
 * 集群部署：登录逐节点尝试，网络故障自动切换。
 */
@Slf4j
@Component
public class NacosAuthManager {

    /** 过期安全窗口：提前 60s 视为过期 */
    private static final long EXPIRE_BUFFER_MS = 60_000L;

    /** 登录路径候选（按顺序探测，端点不存在则尝试下一个） */
    private static final String[] LOGIN_PATHS = {"/v3/auth/login", "/v1/auth/login"};

    private final NacosProperties props;
    private final NacosEndpoints endpoints;
    private final RestClient restClient;
    private final ObjectMapper objectMapper = new ObjectMapper();

    private volatile String cachedToken;
    private volatile long expireAtMs;

    public NacosAuthManager(NacosProperties props) {
        this.props = props;
        this.endpoints = NacosEndpoints.serverNodes(props);
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(props.getConnectTimeoutMs()))
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(Duration.ofMillis(props.getReadTimeoutMs()));
        this.restClient = RestClient.builder()
                .requestFactory(factory)
                .build();
    }

    public synchronized String getToken() {
        if (cachedToken != null && System.currentTimeMillis() < expireAtMs - EXPIRE_BUFFER_MS) {
            return cachedToken;
        }
        return login();
    }

    /** 任一请求 401 时强制刷新（调用方重试一次）。 */
    public synchronized String forceRefresh() {
        log.info("Nacos token 强制刷新（401 触发）");
        return login();
    }

    private String login() {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("username", props.getUsername());
        form.add("password", props.getPassword());

        ResourceAccessException lastNetworkError = null;
        for (int i = 0; i < endpoints.size(); i++) {
            String base = i == 0 ? endpoints.current() : endpoints.failover();
            for (String path : LOGIN_PATHS) {
                ResponseEntity<String> entity;
                try {
                    entity = restClient.post()
                            .uri(base + path)
                            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                            .body(form)
                            .exchange((req, res) -> ResponseEntity.status(res.getStatusCode())
                                    .body(res.bodyTo(String.class)));
                } catch (ResourceAccessException e) {
                    lastNetworkError = e;
                    log.warn("Nacos 节点 {} 登录不可达，尝试下一节点: {}", base, e.getMessage());
                    break; // 网络故障：换节点，不再试其它登录路径
                } catch (Exception e) {
                    throw new BizException(ErrorCode.NACOS_AUTH_ERROR, "Nacos 登录失败: " + e.getMessage());
                }

                int status = entity.getStatusCode().value();
                if (status == 404 || status == 501) {
                    log.debug("Nacos 登录端点不存在，尝试下一候选: {}{}", base, path);
                    continue; // 该节点无此登录路径，试下一个
                }
                if (status == 401 || status == 403) {
                    throw new BizException(ErrorCode.NACOS_AUTH_ERROR,
                            "Nacos 登录被拒绝（账号或密码错误）: " + truncate(entity.getBody()));
                }
                if (!entity.getStatusCode().is2xxSuccessful()) {
                    throw new BizException(ErrorCode.NACOS_AUTH_ERROR,
                            "Nacos 登录失败 HTTP " + status + ": " + truncate(entity.getBody()));
                }
                return cacheToken(entity.getBody(), base + path);
            }
        }
        throw new BizException(ErrorCode.NACOS_AUTH_ERROR, "Nacos 登录失败（全部节点/登录路径不可用）: "
                + (lastNetworkError == null ? "" : lastNetworkError.getMessage()));
    }

    /** 解析 accessToken/tokenTtl 并缓存。 */
    private String cacheToken(String raw, String endpoint) {
        try {
            JsonNode node = objectMapper.readTree(raw);
            String token = node.hasNonNull("accessToken") ? node.get("accessToken").asText()
                    : node.hasNonNull("access_token") ? node.get("access_token").asText() : null;
            if (token == null) {
                throw new BizException(ErrorCode.NACOS_AUTH_ERROR, "Nacos 登录响应缺少 accessToken");
            }
            long ttlSec = node.hasNonNull("tokenTtl") ? node.get("tokenTtl").asLong(18000) : 18000;
            this.cachedToken = token;
            this.expireAtMs = System.currentTimeMillis() + ttlSec * 1000;
            log.info("Nacos 登录成功: endpoint={}, ttl={}s", endpoint, ttlSec);
            return token;
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(ErrorCode.NACOS_AUTH_ERROR, "Nacos 登录响应解析失败: " + e.getMessage());
        }
    }

    private String truncate(String body) {
        if (body == null) {
            return "";
        }
        return body.length() > 200 ? body.substring(0, 200) + "..." : body;
    }
}
