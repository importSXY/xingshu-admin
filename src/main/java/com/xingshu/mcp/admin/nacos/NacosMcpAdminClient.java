package com.xingshu.mcp.admin.nacos;

import com.alibaba.nacos.api.NacosFactory;
import com.alibaba.nacos.api.PropertyKeyConst;
import com.alibaba.nacos.api.exception.NacosException;
import com.alibaba.nacos.api.naming.NamingService;
import com.alibaba.nacos.api.naming.pojo.Instance;
import com.alibaba.nacos.api.naming.pojo.ListView;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.ErrorCode;
import com.xingshu.mcp.admin.nacos.model.NacosMcpModels.EndpointSpecification;
import com.xingshu.mcp.admin.nacos.model.NacosMcpModels.McpListResult;
import com.xingshu.mcp.admin.nacos.model.NacosMcpModels.McpServerDetail;
import com.xingshu.mcp.admin.nacos.model.NacosMcpModels.ServerSpecification;
import com.xingshu.mcp.admin.nacos.model.NacosMcpModels.ToolSpecification;
import com.xingshu.mcp.admin.service.dto.ServiceModels.NamingInstanceDto;
import com.xingshu.mcp.admin.spi.McpRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.ConnectException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * Nacos 3 控制台 MCP 管理 API 封装（前缀 /v3/console/ai/mcp）。
 * 超时：连接 3s / 读 10s；幂等读重试 2 次，写不重试（避免重复创建）；
 * 任一请求 401 → 强制刷新 token 后重试一次。
 */
@Slf4j
@Component
public class NacosMcpAdminClient implements McpRegistry {

    private static final String MCP_API = "/v3/console/ai/mcp";

    private final NacosProperties props;
    private final NacosAuthManager authManager;
    private final NacosEndpoints endpoints;
    private final RestClient restClient;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public NacosMcpAdminClient(NacosProperties props, NacosAuthManager authManager) {
        this.props = props;
        this.authManager = authManager;
        this.endpoints = NacosEndpoints.consoleApi(props);
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(props.getConnectTimeoutMs()))
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(Duration.ofMillis(props.getReadTimeoutMs()));
        this.restClient = RestClient.builder()
                .requestFactory(factory)
                .build();
    }

    @Override
    public String id() {
        return "nacos";
    }

    @Override
    public boolean available() {
        return props.getConsoleBaseUrl() != null && !props.getConsoleBaseUrl().isBlank();
    }

    @Override
    public String unavailableReason() {
        return available() ? null
                : "未配置 Nacos 地址，请设置环境变量 NACOS_SERVER_ADDR（对应 xingshu.nacos.console-base-url）";
    }

    /** 调用前置检查：未配置注册中心时返回可读错误，而不是抛底层连接异常。 */
    private void requireConfigured() {
        if (!available()) {
            throw new BizException(ErrorCode.MCP_REGISTRY_UNAVAILABLE, unavailableReason());
        }
    }

    /** 服务列表（≤500/页）。 */
    public McpListResult list(int pageNo, int pageSize, String search, String searchType) {
        String uri = UriComponentsBuilder.fromPath(MCP_API + "/list")
                .queryParam("pageNo", pageNo)
                .queryParam("pageSize", Math.min(pageSize, 500))
                .queryParam("namespaceId", props.getNamespace())
                .queryParam("search", search == null ? "" : search)
                .queryParam("searchType", searchType == null ? "blur" : searchType)
                .build().toUriString();
        return read(uri, McpListResult.class);
    }

    /** 服务详情（protocol/versionDetail/toolSpec/allVersions 等）。 */
    public McpServerDetail get(String mcpName, String version) {
        UriComponentsBuilder builder = UriComponentsBuilder.fromPath(MCP_API)
                .queryParam("mcpName", mcpName)
                .queryParam("namespaceId", props.getNamespace());
        if (version != null && !version.isBlank()) {
            builder.queryParam("version", version);
        }
        return read(builder.build().toUriString(), McpServerDetail.class);
    }

    /** 创建服务（id 由系统生成）。 */
    public void create(ServerSpecification serverSpec, ToolSpecification toolSpec, EndpointSpecification endpointSpec) {
        write(MCP_API, HttpMethod.POST, specForm(serverSpec, toolSpec, endpointSpec));
    }

    /** 更新服务；发布新版本 = 更新 + versionDetail.version 递增 + latest=true。 */
    public void update(ServerSpecification serverSpec, ToolSpecification toolSpec,
                       EndpointSpecification endpointSpec, boolean latest) {
        MultiValueMap<String, String> form = specForm(serverSpec, toolSpec, endpointSpec);
        form.add("latest", String.valueOf(latest));
        write(MCP_API, HttpMethod.PUT, form);
    }

    /** 删除服务（按 mcpName + version）。 */
    public void delete(String mcpName, String version) {
        String uri = UriComponentsBuilder.fromPath(MCP_API)
                .queryParam("mcpName", mcpName)
                .queryParam("namespaceId", props.getNamespace())
                .queryParam("version", version)
                .build().toUriString();
        write(uri, HttpMethod.DELETE, null);
    }

    /** 批量导入校验（Nacos ≥ 3.1.0）。importType: file/json/url。 */
    public JsonNode importValidate(String importType, JsonNode data) {
        String uri = UriComponentsBuilder.fromPath(MCP_API + "/import/validate")
                .queryParam("namespaceId", props.getNamespace())
                .build().toUriString();
        var body = objectMapper.createObjectNode()
                .put("importType", importType)
                .set("data", data);
        return readJson(writeJson(uri, HttpMethod.POST, body));
    }

    /** 批量导入执行（Nacos ≥ 3.1.0），支持部分导入与冲突策略。 */
    public JsonNode importExecute(JsonNode data, boolean overrideExisting, boolean skipInvalid,
                                  List<String> selectedServers) {
        String uri = UriComponentsBuilder.fromPath(MCP_API + "/import/execute")
                .queryParam("namespaceId", props.getNamespace())
                .build().toUriString();
        ObjectNode body = objectMapper.createObjectNode()
                .put("overrideExisting", overrideExisting)
                .put("skipInvalid", skipInvalid);
        body.set("data", data);
        if (selectedServers != null && !selectedServers.isEmpty()) {
            body.putPOJO("selectedServers", selectedServers);
        }
        return readJson(writeJson(uri, HttpMethod.POST, body));
    }

    /**
     * Nacos 命名服务候选列表（REF 端点下拉）。
     *
     * <p>说明：Nacos 3 已下线 v1 命名服务 HTTP OpenAPI（返回 501），控制台也未暴露
     * naming 列表端点，故此处走 nacos-client gRPC（与 ConfigService 同一鉴权体系）。</p>
     */
    public List<Map<String, String>> listNamingServices(String keyword, String groupName,
                                                        int pageNo, int pageSize) {
        String group = (groupName == null || groupName.isBlank()) ? "DEFAULT_GROUP" : groupName.trim();
        String kw = keyword == null ? "" : keyword.trim();
        try {
            ListView<String> view = namingService().getServicesOfServer(pageNo, Math.min(pageSize, 500), group);
            List<Map<String, String>> result = new ArrayList<>();
            for (String serviceName : view.getData()) {
                if (!kw.isEmpty() && !serviceName.toLowerCase().contains(kw.toLowerCase())) {
                    continue;
                }
                Map<String, String> item = new LinkedHashMap<>();
                item.put("namespaceId", props.getNamespace());
                item.put("groupName", group);
                item.put("serviceName", serviceName);
                result.add(item);
            }
            return result;
        } catch (NacosException e) {
            throw new BizException(ErrorCode.NACOS_ERROR, "Nacos 命名服务列表获取失败: " + e.getMessage());
        }
    }

    /**
     * 注册命名服务实例（管理台手工登记的后端地址）。
     *
     * <p>命名服务不存在时由首个实例注册自动创建；实例注册为持久实例（ephemeral=false），
     * 不会因缺少心跳被 Nacos 剔除，与控制台手动录入语义一致。</p>
     */
    public void registerNamingInstances(String serviceName, String groupName,
                                        List<NamingInstanceDto> instances) {
        String group = (groupName == null || groupName.isBlank()) ? "DEFAULT_GROUP" : groupName.trim();
        try {
            for (NamingInstanceDto dto : instances) {
                Instance instance = new Instance();
                instance.setIp(dto.getIp().trim());
                instance.setPort(dto.getPort());
                instance.setWeight(dto.getWeight() == null ? 1.0 : dto.getWeight());
                instance.setHealthy(true);
                instance.setEnabled(true);
                instance.setEphemeral(false);
                namingService().registerInstance(serviceName.trim(), group, instance);
            }
        } catch (NacosException e) {
            throw new BizException(ErrorCode.NACOS_ERROR,
                    "Nacos 实例注册失败（" + serviceName + "）: " + e.getMessage());
        }
    }

    /** 注销命名服务实例（管理台「当前实例」删除操作），持久实例同样可注销。
     *
     * <p>注意：不能用 deregisterInstance(service, group, ip, port) 重载——它内部默认按
     * 临时实例（ephemeral=true, cluster=DEFAULT）构造 Instance，无法摘除管理台注册的持久实例，
     * 且命中错误类型时服务端的报错链路不完整（可能返回成功但没删）。这里先查实例拿到真实的
     * ephemeral/clusterName，原样回传注销。</p>
     */
    public void deregisterNamingInstance(String serviceName, String groupName, String ip, int port) {
        String group = (groupName == null || groupName.isBlank()) ? "DEFAULT_GROUP" : groupName.trim();
        String service = serviceName.trim();
        String host = ip.trim();
        try {
            Instance target = namingService().getAllInstances(service, group).stream()
                    .filter(i -> host.equals(i.getIp()) && i.getPort() == port)
                    .findFirst()
                    .orElseThrow(() -> new BizException(ErrorCode.NACOS_ERROR,
                            "实例不存在或已被摘除（" + service + " " + host + ":" + port + "）"));
            Instance instance = new Instance();
            instance.setIp(target.getIp());
            instance.setPort(target.getPort());
            instance.setClusterName(target.getClusterName());
            instance.setEphemeral(target.isEphemeral());
            namingService().deregisterInstance(service, group, instance);
        } catch (NacosException e) {
            throw new BizException(ErrorCode.NACOS_ERROR,
                    "Nacos 实例注销失败（" + service + " " + host + ":" + port + "）: " + e.getMessage());
        }
    }

    /** 查询命名服务当前实例（含健康状态），用于管理台展示。 */
    public List<Map<String, Object>> listNamingInstances(String serviceName, String groupName) {
        String group = (groupName == null || groupName.isBlank()) ? "DEFAULT_GROUP" : groupName.trim();
        try {
            List<Instance> instances = namingService().getAllInstances(serviceName.trim(), group);
            List<Map<String, Object>> result = new ArrayList<>();
            for (Instance ins : instances) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("ip", ins.getIp());
                item.put("port", ins.getPort());
                item.put("weight", ins.getWeight());
                item.put("healthy", ins.isHealthy());
                item.put("enabled", ins.isEnabled());
                item.put("ephemeral", ins.isEphemeral());
                item.put("clusterName", ins.getClusterName());
                result.add(item);
            }
            return result;
        } catch (NacosException e) {
            throw new BizException(ErrorCode.NACOS_ERROR,
                    "Nacos 实例查询失败（" + serviceName + "）: " + e.getMessage());
        }
    }

    private volatile NamingService namingService;

    private NamingService namingService() throws NacosException {
        requireConfigured();
        if (namingService == null) {
            synchronized (this) {
                if (namingService == null) {
                    namingService = NacosFactory.createNamingService(nacosClientProperties());
                }
            }
        }
        return namingService;
    }

    /** nacos-client（gRPC）属性：主服务地址 + 鉴权 + 命名空间。 */
    private Properties nacosClientProperties() {
        Properties properties = new Properties();
        properties.put(PropertyKeyConst.SERVER_ADDR, props.serverAddr());
        properties.put(PropertyKeyConst.NAMESPACE, props.getNamespace());
        if (props.getUsername() != null && !props.getUsername().isBlank()) {
            properties.put(PropertyKeyConst.USERNAME, props.getUsername());
            properties.put(PropertyKeyConst.PASSWORD, props.getPassword());
        }
        return properties;
    }

    /** 从网关端点反拉工具（平台数据与运行时对账）。 */
    public JsonNode importToolsFromMcp(String endpoint, String transportType) {
        String uri = UriComponentsBuilder.fromPath(MCP_API + "/importToolsFromMcp")
                .queryParam("endpoint", endpoint)
                .queryParam("transportType", transportType == null ? "sse" : transportType)
                .queryParam("namespaceId", props.getNamespace())
                .build().toUriString();
        return readJson(readRaw(uri));
    }

    // ------------------------------------------------------------------
    // 内部执行骨架：鉴权 + 401 重试 + 读重试
    // ------------------------------------------------------------------

    private <T> T read(String uri, Class<T> type) {
        String body = readRaw(uri);
        try {
            return objectMapper.readValue(unwrap(body), type);
        } catch (Exception e) {
            throw new BizException(ErrorCode.NACOS_ERROR, "Nacos 响应解析失败: " + e.getMessage());
        }
    }

    /**
     * 幂等读：每个候选基址最多各试一次（至少 3 次），网络故障或 404 都切换下一候选。
     * 404 切换用于「控制台端口/contextPath 与实际部署不符」的自动回退。
     */
    private String readRaw(String uri) {
        requireConfigured();
        ResourceAccessException lastNetworkError = null;
        int attempts = Math.max(3, endpoints.size());
        for (int attempt = 1; attempt <= attempts; attempt++) {
            String base = attempt == 1 ? endpoints.current() : endpoints.failover();
            try {
                ResponseEntity<String> entity = exchangeWithAuthRetry(HttpMethod.GET, uri, null, null, base);
                return ensureSuccess(entity, uri);
            } catch (ResourceAccessException e) {
                lastNetworkError = e;
                log.warn("Nacos 读请求网络异常（节点 {}），第 {} 次尝试: {}", base, attempt, e.getMessage());
            } catch (BizException e) {
                if (e.getCode() == ErrorCode.NACOS_NOT_FOUND.getCode() && attempt < attempts) {
                    log.warn("Nacos 读请求 404，切换下一候选基址（第 {} 个 / 共 {} 个）: {}",
                            attempt, attempts, base);
                    continue;
                }
                throw e;
            }
        }
        throw new BizException(ErrorCode.NACOS_TIMEOUT, "Nacos 读请求超时/网络异常: "
                + (lastNetworkError == null ? "" : lastNetworkError.getMessage()));
    }

    /** 写请求（表单）：仅在连接未建立时转移节点重试一次（请求未到达对端，不会重复创建）。 */
    private String write(String uri, HttpMethod method, MultiValueMap<String, String> form) {
        requireConfigured();
        String base = endpoints.current();
        try {
            ResponseEntity<String> entity = exchangeWithAuthRetry(method, uri, form,
                    MediaType.APPLICATION_FORM_URLENCODED, base);
            return ensureSuccess(entity, uri);
        } catch (ResourceAccessException e) {
            if (isConnectFailure(e) && endpoints.size() > 1) {
                return writeFailoverOnce(uri, method, form, base, e);
            }
            throw new BizException(ErrorCode.NACOS_TIMEOUT, "Nacos 写请求超时/网络异常: " + e.getMessage());
        }
    }

    private String writeFailoverOnce(String uri, HttpMethod method, MultiValueMap<String, String> form,
                                     String failedBase, ResourceAccessException cause) {
        String next = endpoints.failover();
        log.warn("Nacos 节点 {} 连接失败，写请求转移节点 {} 重试一次: {}", failedBase, next, cause.getMessage());
        try {
            ResponseEntity<String> entity = exchangeWithAuthRetry(method, uri, form,
                    MediaType.APPLICATION_FORM_URLENCODED, next);
            return ensureSuccess(entity, uri);
        } catch (ResourceAccessException e2) {
            throw new BizException(ErrorCode.NACOS_TIMEOUT, "Nacos 写请求超时/网络异常: " + e2.getMessage());
        }
    }

    /** 写请求（JSON）：仅在连接未建立时转移节点重试一次。 */
    private String writeJson(String uri, HttpMethod method, JsonNode body) {
        requireConfigured();
        String base = endpoints.current();
        try {
            ResponseEntity<String> entity = exchangeWithAuthRetryJson(method, uri, body, base);
            return ensureSuccess(entity, uri);
        } catch (ResourceAccessException e) {
            if (isConnectFailure(e) && endpoints.size() > 1) {
                String next = endpoints.failover();
                log.warn("Nacos 节点 {} 连接失败，写请求转移节点 {} 重试一次: {}", base, next, e.getMessage());
                try {
                    ResponseEntity<String> entity = exchangeWithAuthRetryJson(method, uri, body, next);
                    return ensureSuccess(entity, uri);
                } catch (ResourceAccessException e2) {
                    throw new BizException(ErrorCode.NACOS_TIMEOUT, "Nacos 写请求超时/网络异常: " + e2.getMessage());
                }
            }
            throw new BizException(ErrorCode.NACOS_TIMEOUT, "Nacos 写请求超时/网络异常: " + e.getMessage());
        }
    }

    /** 连接未建立（拒绝/连接超时）才可安全重试写请求：请求未到达对端，不会重复创建。 */
    private boolean isConnectFailure(ResourceAccessException e) {
        Throwable t = e;
        while (t != null) {
            if (t instanceof ConnectException || t instanceof HttpConnectTimeoutException) {
                return true;
            }
            t = t.getCause();
        }
        return false;
    }

    /** 带 token 发起请求；401 时强制刷新 token 重试一次。 */
    private ResponseEntity<String> exchangeWithAuthRetry(HttpMethod method, String uri,
                                                         MultiValueMap<String, String> form, MediaType contentType,
                                                         String base) {
        ResponseEntity<String> entity = doExchange(method, uri, form, authManager.getToken(), contentType, base);
        if (entity.getStatusCode().value() == 401) {
            entity = doExchange(method, uri, form, authManager.forceRefresh(), contentType, base);
        }
        return entity;
    }

    private ResponseEntity<String> exchangeWithAuthRetryJson(HttpMethod method, String uri, JsonNode body, String base) {
        ResponseEntity<String> entity = doExchangeJson(method, uri, body, authManager.getToken(), base);
        if (entity.getStatusCode().value() == 401) {
            entity = doExchangeJson(method, uri, body, authManager.forceRefresh(), base);
        }
        return entity;
    }

    private ResponseEntity<String> doExchange(HttpMethod method, String uri, MultiValueMap<String, String> form,
                                              String token, MediaType contentType, String base) {
        RestClient.RequestBodySpec spec = restClient.method(method).uri(base + uri);
        if (token != null && !token.isBlank()) {
            spec.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        if (form != null && contentType != null) {
            spec.contentType(contentType).body(form);
        }
        return spec.exchange((req, res) -> ResponseEntity.status(res.getStatusCode())
                .body(res.bodyTo(String.class)));
    }

    private ResponseEntity<String> doExchangeJson(HttpMethod method, String uri, JsonNode body, String token, String base) {
        RestClient.RequestBodySpec spec = restClient.method(method).uri(base + uri);
        if (token != null && !token.isBlank()) {
            spec.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        if (body != null) {
            spec.contentType(MediaType.APPLICATION_JSON).body(body);
        }
        return spec.exchange((req, res) -> ResponseEntity.status(res.getStatusCode())
                .body(res.bodyTo(String.class)));
    }

    private String ensureSuccess(ResponseEntity<String> entity, String uri) {
        int status = entity.getStatusCode().value();
        if (status == 401) {
            throw new BizException(ErrorCode.NACOS_AUTH_ERROR, "Nacos 控制台鉴权失败（401）");
        }
        if (status == 404) {
            log.warn("Nacos 返回 404（uri={}）：请确认 context-path（默认 /nacos）与 console-api-url "
                    + "是否指向提供 /v3/console/ai/mcp 的节点（Nacos 3 分离部署时控制台通常在独立端口）", uri);
            throw new BizException(ErrorCode.NACOS_NOT_FOUND);
        }
        if (!entity.getStatusCode().is2xxSuccessful()) {
            log.warn("Nacos 返回非 2xx: status={}, body={}", status, truncate(entity.getBody()));
            throw new BizException(ErrorCode.NACOS_ERROR, "Nacos 返回 " + status + ": " + truncate(entity.getBody()));
        }
        return entity.getBody();
    }

    private MultiValueMap<String, String> specForm(ServerSpecification serverSpec, ToolSpecification toolSpec,
                                                   EndpointSpecification endpointSpec) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("namespaceId", props.getNamespace());
        try {
            form.add("serverSpecification", objectMapper.writeValueAsString(serverSpec));
            if (toolSpec != null) {
                form.add("toolSpecification", objectMapper.writeValueAsString(toolSpec));
            }
            if (endpointSpec != null) {
                form.add("endpointSpecification", objectMapper.writeValueAsString(endpointSpec));
            }
        } catch (Exception e) {
            throw new BizException(ErrorCode.SYSTEM_ERROR, "规格序列化失败: " + e.getMessage());
        }
        return form;
    }

    /** 兼容 Nacos 包裹 {code/message/data} 结构。 */
    private String unwrap(String raw) {
        if (raw == null || raw.isBlank()) {
            return "{}";
        }
        try {
            JsonNode node = objectMapper.readTree(raw);
            if (node.has("data") && (node.get("data").isObject() || node.get("data").isArray())) {
                return objectMapper.writeValueAsString(node.get("data"));
            }
            return raw;
        } catch (Exception e) {
            return raw;
        }
    }

    private JsonNode readJson(String raw) {
        try {
            JsonNode node = objectMapper.readTree(raw == null ? "{}" : raw);
            return node.has("data") ? node.get("data") : node;
        } catch (Exception e) {
            throw new BizException(ErrorCode.NACOS_ERROR, "Nacos 响应解析失败: " + e.getMessage());
        }
    }

    private String truncate(String body) {
        if (body == null) {
            return "";
        }
        return body.length() > 300 ? body.substring(0, 300) + "..." : body;
    }
}
