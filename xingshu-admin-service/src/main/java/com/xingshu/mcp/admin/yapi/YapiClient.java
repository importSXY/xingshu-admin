package com.xingshu.mcp.admin.yapi;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.CryptoUtils;
import com.xingshu.mcp.admin.common.ErrorCode;
import com.xingshu.mcp.admin.spi.ApiDocSource;
import com.xingshu.mcp.admin.yapi.entity.YapiProject;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;

/**
 * YApi OpenAPI 客户端（03 篇 §5.1）：
 * project/get、interface/list_cat、interface/get、interface/getCatMenu 四端点；
 * token 经 AES-256 解密后注入 query param；响应信封 {errcode, errmsg, data} 统一解包。
 */
@Component
@RequiredArgsConstructor
public class YapiClient implements ApiDocSource {

    private final CryptoUtils cryptoUtils;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final Map<String, RestClient> clients = new ConcurrentHashMap<>();

    /** YApi 服务地址（部署方通过 xingshu.yapi.base-url / YAPI_BASE_URL 配置）。 */
    @Value("${xingshu.yapi.base-url:}")
    private String configuredBaseUrl;

    @Override
    public String id() {
        return "yapi";
    }

    @Override
    public boolean available() {
        return configuredBaseUrl != null && !configuredBaseUrl.isBlank();
    }

    @Override
    public String unavailableReason() {
        return available() ? null
                : "未配置 YApi 地址，接口导入不可用，请设置环境变量 YAPI_BASE_URL（对应 xingshu.yapi.base-url）";
    }

    /** 项目名称等基本信息（配置管理连通性测试）。 */
    public JsonNode getProject(YapiProject project) {
        return call(project, UriComponentsBuilder.fromPath("/api/project/get")
                .queryParam("token", token(project))
                .build().toUriString());
    }

    /** 分类下全量接口列表（YApi 默认 limit=10，须自动翻页取全）。 */
    public List<JsonNode> listAllCatInterfaces(YapiProject project, long catId) {
        return fetchAllPages((page, limit) -> call(project, UriComponentsBuilder.fromPath("/api/interface/list_cat")
                .queryParam("cat_id", catId)
                .queryParam("token", token(project))
                .queryParam("page", page)
                .queryParam("limit", limit)
                .build().toUriString()));
    }

    /** 项目全量接口列表（YApi 默认 limit=10，须自动翻页取全）。 */
    public List<JsonNode> listAllInterfaces(YapiProject project) {
        return fetchAllPages((page, limit) -> call(project, UriComponentsBuilder.fromPath("/api/interface/list")
                .queryParam("project_id", project.getProjectId())
                .queryParam("token", token(project))
                .queryParam("page", page)
                .queryParam("limit", limit)
                .build().toUriString()));
    }

    /** 接口详情（批量获取需循环调用）。 */
    public JsonNode getInterface(YapiProject project, long interfaceId) {
        return call(project, UriComponentsBuilder.fromPath("/api/interface/get")
                .queryParam("id", interfaceId)
                .queryParam("token", token(project))
                .build().toUriString());
    }

    /** 分类菜单。 */
    public JsonNode getCatMenu(YapiProject project) {
        return call(project, UriComponentsBuilder.fromPath("/api/interface/getCatMenu")
                .queryParam("project_id", project.getProjectId())
                .queryParam("token", token(project))
                .build().toUriString());
    }

    private static final long PAGE_LIMIT = 100;
    private static final long MAX_PAGES = 200;

    /** 循环翻页直到取空页或达到 total，防御异常 total 时硬性封顶。 */
    private List<JsonNode> fetchAllPages(BiFunction<Long, Long, JsonNode> fetcher) {
        List<JsonNode> all = new ArrayList<>();
        for (long page = 1; page <= MAX_PAGES; page++) {
            JsonNode data = fetcher.apply(page, PAGE_LIMIT);
            JsonNode list = (data != null && data.has("list")) ? data.get("list") : data;
            if (list == null || !list.isArray() || list.isEmpty()) {
                break;
            }
            list.forEach(all::add);
            long total = (data != null && data.has("total")) ? data.get("total").asLong() : all.size();
            if (all.size() >= total) {
                break;
            }
        }
        return all;
    }

    /** 用 token 反查项目 _id：/api/project/get 只依赖 token，因此添加项目时无需手填 project_id。 */
    public long fetchProjectId(String baseUrl, String tokenPlain) {
        JsonNode data = call(baseUrl, UriComponentsBuilder.fromPath("/api/project/get")
                .queryParam("token", tokenPlain)
                .build().toUriString());
        if (data == null || !data.has("_id")) {
            throw new BizException(ErrorCode.YAPI_ERROR, "YApi 未返回项目信息，请检查 token 是否正确");
        }
        return data.get("_id").asLong();
    }

    private String token(YapiProject project) {
        return cryptoUtils.decrypt(project.getTokenCipher());
    }

    private JsonNode call(YapiProject project, String uri) {
        return call(project.getBaseUrl(), uri);
    }

    private JsonNode call(String baseUrl, String uri) {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new BizException(ErrorCode.API_DOC_SOURCE_UNAVAILABLE, unavailableReason());
        }
        RestClient client = clients.computeIfAbsent(baseUrl, base -> {
            HttpClient httpClient = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(3))
                    .build();
            JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
            factory.setReadTimeout(Duration.ofSeconds(10));
            return RestClient.builder().requestFactory(factory).baseUrl(base).build();
        });
        String raw;
        try {
            raw = client.get().uri(uri).retrieve().body(String.class);
        } catch (Exception e) {
            throw new BizException(ErrorCode.YAPI_ERROR, "YApi 调用失败: " + e.getMessage());
        }
        return unwrap(raw);
    }

    /** 解包 {errcode, errmsg, data}；40011/40022 → token 失效。 */
    private JsonNode unwrap(String raw) {
        try {
            JsonNode node = objectMapper.readTree(raw == null ? "{}" : raw);
            int errcode = node.has("errcode") ? node.get("errcode").asInt() : 0;
            if (errcode == 0) {
                return node.get("data");
            }
            String errmsg = node.hasNonNull("errmsg") ? node.get("errmsg").asText() : "未知错误";
            if (errcode == 40011 || errcode == 40022) {
                throw new BizException(ErrorCode.YAPI_AUTH_ERROR, "YApi token 失效或权限不足: " + errmsg);
            }
            throw new BizException(ErrorCode.YAPI_ERROR, "YApi 返回 errcode=" + errcode + ": " + errmsg);
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(ErrorCode.YAPI_ERROR, "YApi 响应解析失败: " + e.getMessage());
        }
    }
}
