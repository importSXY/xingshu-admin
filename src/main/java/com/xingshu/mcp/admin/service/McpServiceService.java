package com.xingshu.mcp.admin.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.JsonNode;
import com.xingshu.mcp.admin.auth.SecurityUtils;
import com.xingshu.mcp.admin.audit.Audited;
import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.ErrorCode;
import com.xingshu.mcp.admin.common.PageResult;
import com.xingshu.mcp.admin.common.ToolNameValidator;
import com.xingshu.mcp.admin.monitor.GatewayInternalClient;
import com.xingshu.mcp.admin.nacos.NacosProperties;
import com.xingshu.mcp.admin.nacos.ServiceListPublisher;
import com.xingshu.mcp.admin.nacos.model.NacosMcpModels.EndpointSpecification;
import com.xingshu.mcp.admin.nacos.model.NacosMcpModels.McpListResult;
import com.xingshu.mcp.admin.nacos.model.NacosMcpModels.McpServerDetail;
import com.xingshu.mcp.admin.nacos.model.NacosMcpModels.RemoteServerConfig;
import com.xingshu.mcp.admin.nacos.model.NacosMcpModels.ServerSpecification;
import com.xingshu.mcp.admin.nacos.model.NacosMcpModels.Tool;
import com.xingshu.mcp.admin.nacos.model.NacosMcpModels.ToolMeta;
import com.xingshu.mcp.admin.nacos.model.NacosMcpModels.ToolSpecification;
import com.xingshu.mcp.admin.nacos.model.NacosMcpModels.VersionDetail;
import com.xingshu.mcp.admin.service.dto.ServiceModels.BindingDto;
import com.xingshu.mcp.admin.service.dto.ServiceModels.EndpointDto;
import com.xingshu.mcp.admin.service.dto.ServiceModels.NamingInstanceDto;
import com.xingshu.mcp.admin.service.dto.ServiceModels.ServiceListItem;
import com.xingshu.mcp.admin.spi.McpRegistry;
import com.xingshu.mcp.admin.spi.ServiceListStore;
import com.xingshu.mcp.admin.service.dto.ServiceModels.ServiceUpsertRequest;
import com.xingshu.mcp.admin.service.dto.ServiceModels.ToolDescriptionParts;
import com.xingshu.mcp.admin.service.dto.ServiceModels.ToolDto;
import com.xingshu.mcp.admin.service.dto.ServiceModels.ToolMetaDto;
import com.xingshu.mcp.admin.service.dto.ServiceModels.ToolSpecDto;
import com.xingshu.mcp.admin.service.dto.ServiceModels.ToolUpsertRequest;
import com.xingshu.mcp.admin.service.dto.TemplateValidateModels.ValidateResult;
import com.xingshu.mcp.admin.service.entity.ServiceBinding;
import com.xingshu.mcp.admin.service.mapper.ServiceBindingMapper;
import com.xingshu.mcp.admin.system.entity.GatewayInstance;
import com.xingshu.mcp.admin.system.service.GatewayInstanceService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * MCP 服务/工具管理编排（03 篇 §4）：
 * 实体读写走 Nacos（事实源），业务元数据落 service_bindings；
 * 「上线/下线」= 服务清单配置发布 + 短重试逐实例验证清单/工具生效。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class McpServiceService {

    /** 发布后首次校验等待（吸收 Nacos 推送延迟）。 */
    private static final long VERIFY_INITIAL_DELAY_MS = 2000L;

    /** 未命中时的重试间隔。 */
    private static final long VERIFY_INTERVAL_MS = 2000L;

    /** 每实例最多校验次数。 */
    private static final int VERIFY_ATTEMPTS = 3;

    private final McpRegistry mcpRegistry;
    private final NacosProperties nacosProperties;
    private final ServiceListStore serviceListStore;
    private final ServiceBindingMapper bindingMapper;
    private final ToolDescriptionService toolDescriptionService;
    private final TemplateValidator templateValidator;
    private final GatewayInternalClient internalClient;
    private final GatewayInstanceService instanceService;
    private final EndpointSpecResolver endpointSpecResolver;
    private final ExecutorService toolCountExecutor = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "mcp-tool-count-fetcher");
        t.setDaemon(true);
        return t;
    });

    // ------------------------------------------------------------------
    // 服务 CRUD
    // ------------------------------------------------------------------

    public PageResult<ServiceListItem> list(int pageNo, int pageSize, String search, String searchType) {
        if (SecurityUtils.requiresOwnerIsolation()) {
            return listOwnedOnly(pageNo, pageSize, search, searchType);
        }
        McpListResult result = mcpRegistry.list(pageNo, pageSize, search, searchType);
        List<McpServerDetail> items = result.getItems() == null ? List.of() : result.getItems();
        Set<String> onlineNames = safeOnlineNames();
        Map<String, ServiceBinding> bindingMap = bindingsOf(
                items.stream().map(McpServerDetail::getName).toList());
        Map<String, Long> toolCounts = resolveToolCounts(items);
        List<ServiceListItem> views = items.stream()
                .map(d -> toListItem(d, onlineNames, bindingMap, toolCounts)).toList();
        return PageResult.of(result.getTotalCount(), pageNo, pageSize, views);
    }

    /**
     * 研发且非管理员的可见域：仅创建人为自己的服务（无归属数据仅管理员可见）。
     * 归属过滤必须先于分页，故翻页拉全 Nacos 清单后内存过滤、内存分页；
     * 工具清单也按此收窄（工具归属跟随服务创建人）。
     */
    private PageResult<ServiceListItem> listOwnedOnly(int pageNo, int pageSize, String search, String searchType) {
        List<McpServerDetail> all = new ArrayList<>();
        long nacosTotal;
        int nacosPage = 1;
        do {
            McpListResult r = mcpRegistry.list(nacosPage, 500, search, searchType);
            nacosTotal = r.getTotalCount();
            if (r.getItems() != null) {
                all.addAll(r.getItems());
            }
            nacosPage++;
        } while (all.size() < nacosTotal && nacosPage <= 20); // 页数上限防异常死循环

        Map<String, ServiceBinding> bindingMap = bindingsOf(
                all.stream().map(McpServerDetail::getName).toList());
        List<McpServerDetail> mine = all.stream()
                .filter(d -> {
                    ServiceBinding b = bindingMap.get(d.getName());
                    return b != null && SecurityUtils.ownedByMe(b.getCreatedBy());
                })
                .toList();
        Set<String> onlineNames = safeOnlineNames();
        Map<String, Long> toolCounts = resolveToolCounts(mine);
        List<ServiceListItem> views = mine.stream()
                .map(d -> toListItem(d, onlineNames, bindingMap, toolCounts)).toList();
        int from = Math.min((pageNo - 1) * pageSize, views.size());
        int to = Math.min(from + pageSize, views.size());
        return PageResult.of(views.size(), pageNo, pageSize, views.subList(from, to));
    }

    /**
     * Nacos 列表接口（McpServerBasicInfo）不返回 toolCount/toolSpec，
     * 对缺失的项并行回源详情接口补齐；失败按 0 展示，不阻塞列表渲染。
     */
    private Map<String, Long> resolveToolCounts(List<McpServerDetail> items) {
        Map<String, Long> counts = new ConcurrentHashMap<>();
        List<CompletableFuture<Void>> futures = items.stream()
                .filter(d -> d.getToolCount() == null
                        && (d.getToolSpec() == null || d.getToolSpec().getTools() == null))
                .map(d -> CompletableFuture.runAsync(() -> {
                    try {
                        McpServerDetail detail = mcpRegistry.get(d.getName(), null);
                        long count = detail.getToolCount() != null ? detail.getToolCount()
                                : (detail.getToolSpec() == null || detail.getToolSpec().getTools() == null
                                ? 0 : detail.getToolSpec().getTools().size());
                        counts.put(d.getName(), count);
                    } catch (Exception e) {
                        log.warn("获取服务 {} 工具数失败，列表按 0 展示: {}", d.getName(), e.getMessage());
                    }
                }, toolCountExecutor))
                .toList();
        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();
        return counts;
    }

    public Map<String, Object> detail(String name, String version) {
        McpServerDetail d = requireDetail(name, version);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", d.getId());
        view.put("name", d.getName());
        view.put("protocol", d.getProtocol());
        view.put("frontProtocol", d.getFrontProtocol());
        view.put("description", d.getDescription());
        view.put("namespaceId", d.getNamespaceId());
        view.put("remoteServerConfig", d.getRemoteServerConfig());
        view.put("versionDetail", d.getVersionDetail());
        view.put("endpointSpec", endpointSpecResolver.resolve(d));
        view.put("toolSpec", d.getToolSpec());
        view.put("allVersions", d.getAllVersions());
        view.put("allVersionDetails", d.getAllVersionDetails());
        view.put("binding", bindingOf(name));
        view.put("status", safeOnlineNames().contains(name) ? "online" : "registered");
        return view;
    }

    @Audited(action = "service.create", targetType = "service", targetId = "#request.name")
    public void create(ServiceUpsertRequest request) {
        validateToolSpec(request.getToolSpecification());
        registerEndpointInstances(request.getEndpoint());
        ServerSpecification spec = buildServerSpec(request, null, request.getVersion());
        mcpRegistry.create(spec, toNacosToolSpec(request.getToolSpecification()), toEndpointSpec(request.getEndpoint()));
        upsertBinding(request);
    }

    @Audited(action = "service.update", targetType = "service", targetId = "#name")
    public void update(String name, ServiceUpsertRequest request) {
        McpServerDetail existing = requireDetail(name, null);
        validateToolSpec(request.getToolSpecification());
        registerEndpointInstances(request.getEndpoint());
        String version = existing.getVersionDetail() != null && StringUtils.hasText(existing.getVersionDetail().getVersion())
                ? existing.getVersionDetail().getVersion() : request.getVersion();
        ServerSpecification spec = buildServerSpec(request, existing.getId(), version);
        spec.setName(name);
        // 编辑基本信息/实例地址时表单不带工具规格，须保留 Nacos 中已有工具，
        // 否则 Nacos 会将缺失的 toolSpecification 视为清空，导致该服务工具被抹掉。
        ToolSpecification toolSpec = request.getToolSpecification() != null
                ? toNacosToolSpec(request.getToolSpecification()) : existing.getToolSpec();
        mcpRegistry.update(spec, toolSpec, toEndpointSpec(request.getEndpoint()), false);
        upsertBinding(request);
    }

    @Audited(action = "service.delete", targetType = "service", targetId = "#name")
    public void delete(String name, String version) {
        requireDetail(name, version);
        mcpRegistry.delete(name, version);
        // 整个服务不复存在时，清理平台私有数据并从清单下线
        try {
            mcpRegistry.get(name, null);
        } catch (BizException e) {
            bindingMapper.delete(Wrappers.<ServiceBinding>lambdaQuery()
                    .eq(ServiceBinding::getMcpServiceName, name));
            toolDescriptionService.removeByService(name);
            try {
                serviceListStore.offline(name);
            } catch (Exception ex) {
                log.warn("删除服务后清理清单失败（{}），需人工核对: {}", name, ex.getMessage());
            }
        }
    }

    /**
     * 发布新版本：复制当前 latest 内容 + versionDetail.version 递增 + latest=true。
     */
    @Audited(action = "service.publish", targetType = "service", targetId = "#name + '@' + #version")
    public void publish(String name, String version) {
        McpServerDetail existing = requireDetail(name, null);
        ServerSpecification spec = new ServerSpecification();
        spec.setId(existing.getId());
        spec.setName(existing.getName());
        spec.setProtocol(existing.getProtocol());
        spec.setFrontProtocol(existing.getFrontProtocol());
        spec.setDescription(existing.getDescription());
        spec.setNamespaceId(existing.getNamespaceId());
        spec.setRemoteServerConfig(existing.getRemoteServerConfig());
        VersionDetail vd = new VersionDetail();
        vd.setVersion(normalizeVersion(version));
        vd.setReleaseDate(LocalDate.now().toString());
        vd.setIsLatest(true);
        spec.setVersionDetail(vd);
        mcpRegistry.update(spec, existing.getToolSpec(), endpointSpecResolver.requireForUpdate(existing), true);
    }

    /** 版本号归一化：Nacos 展示层自动加 v 前缀，入库前统一剥掉用户可能输入的 v/V，避免出现 vv1.0.0。 */
    private static String normalizeVersion(String version) {
        if (!StringUtils.hasText(version)) {
            return "1.0.0";
        }
        String v = version.trim().replaceAll("^[vV]+", "");
        return StringUtils.hasText(v) ? v : "1.0.0";
    }

    /**
     * 上线：服务名加入所属分组的清单并发布，2s 后逐实例验证生效。
     *
     * <p>分组来自 service_bindings.server_group（空 = default），决定客户端从哪个 MCP 端点看到该服务的工具。</p>
     */
    @Audited(action = "service.online", targetType = "service", targetId = "#name")
    public Map<String, Object> online(String name) {
        requireDetail(name, null);
        Set<String> names = serviceListStore.online(name, resolveGroup(name));
        return verifyEffect(name, true, names);
    }

    /**
     * 下线：服务名移出清单并发布，2s 后逐实例验证生效。
     */
    @Audited(action = "service.offline", targetType = "service", targetId = "#name")
    public Map<String, Object> offline(String name) {
        Set<String> names = serviceListStore.offline(name);
        return verifyEffect(name, false, names);
    }

    // ------------------------------------------------------------------
    // 工具管理（增量编辑 toolSpecification 后 update(latest=true)）
    // ------------------------------------------------------------------

    public List<Map<String, Object>> listTools(String name) {
        McpServerDetail d = requireDetail(name, null);
        ToolSpecification ts = d.getToolSpec();
        if (ts == null || ts.getTools() == null) {
            return List.of();
        }
        Map<String, ToolMeta> metaMap = ts.getToolsMeta() == null ? Map.of() : ts.getToolsMeta();
        Map<String, ToolDescriptionParts> descMap = toolDescriptionService.partsMap(name);
        return ts.getTools().stream()
                .map(t -> toToolView(t, metaMap.get(t.getName()), descMap.get(t.getName())))
                .toList();
    }

    /**
     * 客户端接入信息：客户端连的是网关的虚拟 MCP Server 端点，而不是某个服务的注册地址。
     *
     * <p>返回本服务所属分组、端点路径、各网关实例的完整 URL、以及网关侧实际暴露的工具名
     * （{@code {service}_tools_{tool}}），供详情页「接入」区块直接展示与复制。</p>
     */
    public Map<String, Object> connection(String name) {
        McpServerDetail detail = requireDetail(name, null);
        String group = resolveGroup(name);
        String endpoint = ServiceListPublisher.endpointOf(group);
        String toolPrefix = name + ToolNameValidator.TOOLS_SEPARATOR;

        List<Map<String, Object>> tools = new ArrayList<>();
        ToolSpecification ts = detail.getToolSpec();
        if (ts != null && ts.getTools() != null) {
            Map<String, ToolMeta> metaMap = ts.getToolsMeta() == null ? Map.of() : ts.getToolsMeta();
            for (Tool tool : ts.getTools()) {
                ToolMeta meta = metaMap.get(tool.getName());
                if (meta != null && Boolean.FALSE.equals(meta.getEnabled())) {
                    continue;
                }
                Map<String, Object> view = new LinkedHashMap<>();
                view.put("name", tool.getName());
                view.put("exposedName", toolPrefix + tool.getName());
                view.put("description", tool.getDescription());
                tools.add(view);
            }
        }

        List<Map<String, Object>> candidates = new ArrayList<>();
        for (GatewayInstance instance : instanceService.listEnabled()) {
            String baseUrl = instance.getBaseUrl() == null ? "" : instance.getBaseUrl().trim().replaceAll("/+$", "");
            Map<String, Object> candidate = new LinkedHashMap<>();
            candidate.put("instanceId", instance.getId());
            candidate.put("name", instance.getName());
            candidate.put("envTag", instance.getEnvTag());
            candidate.put("url", baseUrl + endpoint);
            candidates.add(candidate);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("name", name);
        result.put("group", group);
        result.put("endpoint", endpoint);
        result.put("transport", "streamable-http");
        result.put("online", safeOnlineNames().contains(name));
        result.put("toolPrefix", toolPrefix);
        result.put("tools", tools);
        result.put("candidates", candidates);
        result.put("hint", "客户端连接的是网关的虚拟 MCP Server 端点，本服务的工具在网关中以 " + toolPrefix
                + " 前缀暴露；服务未上线时不会出现在 tools/list 中。");
        return result;
    }

    public Map<String, Object> getTool(String name, String toolName) {
        return listTools(name).stream()
                .filter(t -> toolName.equals(t.get("name")))
                .findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.VALIDATION_ERROR,
                        "工具不存在: " + name + "/" + toolName));
    }

    @Audited(action = "tool.add", targetType = "tool", targetId = "#name + '/' + #request.name")
    public void addTool(String name, ToolUpsertRequest request) {
        ToolNameValidator.validate(request.getName());
        validateTemplate(request);
        McpServerDetail d = requireDetail(name, null);
        ToolSpecification ts = ensureToolSpec(d);
        boolean exists = ts.getTools().stream().anyMatch(t -> request.getName().equals(t.getName()));
        if (exists) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "工具已存在: " + request.getName());
        }
        ts.getTools().add(toTool(request));
        ts.getToolsMeta().put(request.getName(), toMeta(request));
        updateToolSpec(d, ts);
        toolDescriptionService.save(name, request.getName(), request.getDescriptionParts(), "manual");
    }

    @Audited(action = "tool.update", targetType = "tool", targetId = "#name + '/' + #toolName")
    public void updateTool(String name, String toolName, ToolUpsertRequest request) {
        validateTemplate(request);
        McpServerDetail d = requireDetail(name, null);
        ToolSpecification ts = ensureToolSpec(d);
        int index = -1;
        for (int i = 0; i < ts.getTools().size(); i++) {
            if (toolName.equals(ts.getTools().get(i).getName())) {
                index = i;
                break;
            }
        }
        if (index < 0) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "工具不存在: " + toolName);
        }
        request.setName(toolName);
        ts.getTools().set(index, toTool(request));
        ts.getToolsMeta().put(toolName, toMeta(request));
        updateToolSpec(d, ts);
        toolDescriptionService.save(name, toolName, request.getDescriptionParts(), "manual");
    }

    @Audited(action = "tool.delete", targetType = "tool", targetId = "#name + '/' + #toolName")
    public void deleteTool(String name, String toolName) {
        McpServerDetail d = requireDetail(name, null);
        ToolSpecification ts = ensureToolSpec(d);
        boolean removed = ts.getTools().removeIf(t -> toolName.equals(t.getName()));
        ts.getToolsMeta().remove(toolName);
        if (!removed) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "工具不存在: " + toolName);
        }
        updateToolSpec(d, ts);
        toolDescriptionService.remove(name, toolName);
    }

    @Audited(action = "tool.toggle", targetType = "tool", targetId = "#name + '/' + #toolName")
    public void toggleTool(String name, String toolName, boolean enabled) {
        McpServerDetail d = requireDetail(name, null);
        ToolSpecification ts = ensureToolSpec(d);
        ToolMeta meta = ts.getToolsMeta().computeIfAbsent(toolName, k -> new ToolMeta());
        meta.setEnabled(enabled);
        updateToolSpec(d, ts);
    }

    // ------------------------------------------------------------------
    // 内部实现
    // ------------------------------------------------------------------

    private McpServerDetail requireDetail(String name, String version) {
        McpServerDetail detail = mcpRegistry.get(name, version);
        if (detail == null || detail.getName() == null) {
            throw new BizException(ErrorCode.NACOS_NOT_FOUND, "MCP 服务不存在: " + name);
        }
        return detail;
    }

    private void updateToolSpec(McpServerDetail d, ToolSpecification ts) {
        ServerSpecification spec = new ServerSpecification();
        spec.setId(d.getId());
        spec.setName(d.getName());
        spec.setProtocol(d.getProtocol());
        spec.setFrontProtocol(d.getFrontProtocol());
        spec.setDescription(d.getDescription());
        spec.setNamespaceId(d.getNamespaceId());
        spec.setRemoteServerConfig(d.getRemoteServerConfig());
        spec.setVersionDetail(d.getVersionDetail());
        mcpRegistry.update(spec, ts, endpointSpecResolver.requireForUpdate(d), true);
    }

    private void validateTemplate(ToolUpsertRequest request) {
        if (request.getRequestTemplate() == null) {
            return;
        }
        ValidateResult result = templateValidator.validate(request.getRequestTemplate(), request.getInputSchema());
        if (!result.isValid()) {
            throw new BizException(ErrorCode.TEMPLATE_INVALID, String.join("；", result.getErrors()));
        }
    }

    /** 服务级校验：工具名规范 + 每个工具的模版子集校验。 */
    private void validateToolSpec(ToolSpecDto toolSpec) {
        if (toolSpec == null || toolSpec.getTools() == null) {
            return;
        }
        Map<String, ToolDto> toolsByName = toolSpec.getTools().stream()
                .collect(Collectors.toMap(ToolDto::getName, Function.identity(), (a, b) -> a));
        for (ToolDto tool : toolSpec.getTools()) {
            ToolNameValidator.validate(tool.getName());
        }
        if (toolSpec.getToolsMeta() != null) {
            toolSpec.getToolsMeta().forEach((toolName, meta) -> {
                if (meta == null || meta.getTemplates() == null) {
                    return;
                }
                Object template = meta.getTemplates().get("json-go-template");
                if (template instanceof Map<?, ?> templateMap) {
                    ToolDto tool = toolsByName.get(toolName);
                    @SuppressWarnings("unchecked")
                    Map<String, Object> casted = TemplateShape.flatten((Map<String, Object>) templateMap);
                    ValidateResult result = templateValidator.validate(casted,
                            tool == null ? null : tool.getInputSchema());
                    if (!result.isValid()) {
                        throw new BizException(ErrorCode.TEMPLATE_INVALID,
                                "工具 " + toolName + " 模版校验失败: " + String.join("；", result.getErrors()));
                    }
                }
            });
        }
    }

    /**
     * 组装服务声明，与 Nacos 控制台一致：
     * protocol=后端传输协议（http/https，HTTP 转 MCP），frontProtocol=对外 MCP 协议。
     * 非 stdio 且带端点时必须携带 remoteServerConfig 外壳——Nacos 服务端
     * injectToolAndEndpoint 无条件调用 getRemoteServerConfig().setServiceRef()，为 null 会 NPE；
     * 但 exportPath 仅 MCP 代理场景使用，HTTP 转 MCP 不填（与控制台一致，不默认 /mcp）。
     */
    private ServerSpecification buildServerSpec(ServiceUpsertRequest request, String id, String version) {
        ServerSpecification spec = new ServerSpecification();
        spec.setId(id);
        spec.setName(request.getName());
        spec.setProtocol(StringUtils.hasText(request.getProtocol()) ? request.getProtocol() : "http");
        spec.setFrontProtocol(StringUtils.hasText(request.getFrontProtocol())
                ? request.getFrontProtocol() : "mcp-streamable");
        spec.setDescription(request.getDescription());
        spec.setEnabled(true);
        if (request.getEndpoint() != null) {
            RemoteServerConfig remote = new RemoteServerConfig();
            if (StringUtils.hasText(request.getEndpoint().getExportPath())) {
                remote.setExportPath(request.getEndpoint().getExportPath().trim());
            }
            spec.setRemoteServerConfig(remote);
        }
        VersionDetail vd = new VersionDetail();
        vd.setVersion(normalizeVersion(version));
        vd.setReleaseDate(LocalDate.now().toString());
        vd.setIsLatest(true);
        spec.setVersionDetail(vd);
        return spec;
    }

    /**
     * REF 端点附带实例时，先注册到 Nacos 命名服务（服务不存在则自动创建），
     * 使管理台无需跳转 Nacos 控制台即可完成「建服务 + 挂实例」。
     */
    private void registerEndpointInstances(EndpointDto dto) {
        if (dto == null || !"REF".equalsIgnoreCase(dto.getType())) {
            return;
        }
        List<NamingInstanceDto> instances = dto.getInstances();
        if (instances == null || instances.isEmpty()) {
            return;
        }
        if (!StringUtils.hasText(dto.getServiceName())) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "注册实例前必须先指定命名服务名");
        }
        for (NamingInstanceDto ins : instances) {
            if (ins == null || !StringUtils.hasText(ins.getIp())) {
                throw new BizException(ErrorCode.VALIDATION_ERROR, "实例 IP/主机不能为空");
            }
            if (ins.getPort() == null || ins.getPort() < 1 || ins.getPort() > 65535) {
                throw new BizException(ErrorCode.VALIDATION_ERROR,
                        "实例端口不合法: " + ins.getIp() + ":" + ins.getPort());
            }
            if (ins.getWeight() != null && (ins.getWeight() < 0 || ins.getWeight() > 10000)) {
                throw new BizException(ErrorCode.VALIDATION_ERROR,
                        "实例权重需在 0~10000 之间: " + ins.getIp());
            }
        }
        mcpRegistry.registerNamingInstances(dto.getServiceName(), dto.getGroupName(), instances);
    }

    /**
     * 组装端点声明，与 Nacos 控制台提交结构完全一致：
     * REF → data{namespaceId, groupName, serviceName, transportProtocol}；
     * DIRECT → data{address, port, transportProtocol}。
     */
    private EndpointSpecification toEndpointSpec(EndpointDto dto) {
        if (dto == null) {
            return null;
        }
        EndpointSpecification spec = new EndpointSpecification();
        Map<String, String> data = new LinkedHashMap<>();
        String transportProtocol = StringUtils.hasText(dto.getTransportProtocol())
                ? dto.getTransportProtocol() : "http";
        if ("DIRECT".equalsIgnoreCase(dto.getType())) {
            if (!StringUtils.hasText(dto.getAddress()) || dto.getPort() == null) {
                throw new BizException(ErrorCode.VALIDATION_ERROR, "DIRECT 端点必须填写地址与端口");
            }
            spec.setType("DIRECT");
            data.put("address", dto.getAddress().trim());
            data.put("port", String.valueOf(dto.getPort()));
        } else {
            if (!StringUtils.hasText(dto.getServiceName())) {
                throw new BizException(ErrorCode.VALIDATION_ERROR, "REF 端点必须指定命名服务名");
            }
            spec.setType("REF");
            String namespaceId = StringUtils.hasText(dto.getNamespaceId()) ? dto.getNamespaceId().trim()
                    : (StringUtils.hasText(nacosProperties.getNamespace()) ? nacosProperties.getNamespace() : "public");
            data.put("namespaceId", namespaceId);
            data.put("groupName", StringUtils.hasText(dto.getGroupName()) ? dto.getGroupName().trim() : "DEFAULT_GROUP");
            data.put("serviceName", dto.getServiceName().trim());
        }
        data.put("transportProtocol", transportProtocol);
        spec.setData(data);
        return spec;
    }

    private ToolSpecification toNacosToolSpec(ToolSpecDto dto) {
        if (dto == null) {
            return null;
        }
        ToolSpecification ts = new ToolSpecification();
        if (dto.getTools() != null) {
            List<Tool> tools = dto.getTools().stream().map(t -> {
                Tool tool = new Tool();
                tool.setName(t.getName());
                tool.setDescription(t.getDescription());
                tool.setInputSchema(t.getInputSchema());
                return tool;
            }).collect(Collectors.toCollection(ArrayList::new));
            ts.setTools(tools);
        }
        if (dto.getToolsMeta() != null) {
            Map<String, ToolMeta> metaMap = new HashMap<>();
            dto.getToolsMeta().forEach((k, v) -> {
                ToolMeta meta = new ToolMeta();
                meta.setEnabled(v.getEnabled());
                meta.setTemplates(v.getTemplates());
                metaMap.put(k, meta);
            });
            ts.setToolsMeta(metaMap);
        }
        return ts;
    }

    private ToolSpecification ensureToolSpec(McpServerDetail d) {
        ToolSpecification ts = d.getToolSpec();
        if (ts == null) {
            ts = new ToolSpecification();
        }
        if (ts.getTools() == null) {
            ts.setTools(new ArrayList<>());
        }
        if (ts.getToolsMeta() == null) {
            ts.setToolsMeta(new HashMap<>());
        }
        return ts;
    }

    private Tool toTool(ToolUpsertRequest request) {
        Tool tool = new Tool();
        tool.setName(request.getName());
        tool.setDescription(resolveDescription(request));
        tool.setInputSchema(request.getInputSchema());
        return tool;
    }

    /** 结构化描述优先；四段全空时回退到成品 description（兼容未升级的调用方）。 */
    private String resolveDescription(ToolUpsertRequest request) {
        String composed = toolDescriptionService.compose(request.getDescriptionParts());
        return composed != null ? composed : request.getDescription();
    }

    private ToolMeta toMeta(ToolUpsertRequest request) {
        ToolMeta meta = new ToolMeta();
        meta.setEnabled(request.getEnabled() == null || request.getEnabled());
        if (request.getRequestTemplate() != null) {
            meta.setTemplates(Map.of("json-go-template", TemplateShape.wrap(request.getRequestTemplate())));
        }
        return meta;
    }

    private Map<String, Object> toToolView(Tool tool, ToolMeta meta, ToolDescriptionParts parts) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("name", tool.getName());
        view.put("description", tool.getDescription());
        view.put("descriptionParts", parts);
        view.put("inputSchema", tool.getInputSchema());
        view.put("enabled", meta == null || meta.getEnabled() == null || meta.getEnabled());
        Object template = meta == null || meta.getTemplates() == null
                ? null : meta.getTemplates().get("json-go-template");
        @SuppressWarnings("unchecked")
        Map<String, Object> templateMap = template instanceof Map ? (Map<String, Object>) template : null;
        view.put("requestTemplate", TemplateShape.flatten(templateMap));
        return view;
    }

    // ------------------------------------------------------------------
    // 清单发布生效验证
    // ------------------------------------------------------------------

    /**
     * 上线/下线生效验证：以「实例清单（serviceNames）」为判定依据，短重试吸收 Nacos 推送延迟；
     * 工具注册情况作为第二维返回（工具依赖 Nacos 服务详情，可能比清单晚一拍）。
     *
     * @return serviceNames / verified / pending / toolPending / details / message
     */
    private Map<String, Object> verifyEffect(String name, boolean expectOnline, Set<String> publishedNames) {
        sleepQuietly(VERIFY_INITIAL_DELAY_MS);
        List<String> verified = new ArrayList<>();
        List<String> pending = new ArrayList<>();
        List<String> toolPending = new ArrayList<>();
        List<Map<String, Object>> details = new ArrayList<>();
        for (GatewayInstance instance : instanceService.listEnabled()) {
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("baseUrl", instance.getBaseUrl());
            String listState = "PENDING";
            String toolState = "UNKNOWN";
            String error = null;
            for (int attempt = 1; attempt <= VERIFY_ATTEMPTS; attempt++) {
                try {
                    JsonNode serviceList = internalClient.fetchServiceList(instance);
                    listState = containsService(serviceList, name) == expectOnline ? "OK" : "PENDING";
                    if ("OK".equals(listState)) {
                        toolState = verifyTools(instance, name, expectOnline);
                        // 下线只需清单移除；上线再给工具注册留出重试（watcher 收敛为秒级）
                        if (!expectOnline || "OK".equals(toolState)) {
                            break;
                        }
                    }
                    error = null;
                } catch (Exception e) {
                    // 不可达多为令牌不一致/网络问题，重试无意义，直接记错误
                    listState = "UNREACHABLE";
                    error = e.getMessage();
                    break;
                }
                if (attempt < VERIFY_ATTEMPTS) {
                    sleepQuietly(VERIFY_INTERVAL_MS);
                }
            }
            detail.put("serviceList", listState);
            detail.put("tools", toolState);
            if (error != null) {
                detail.put("error", error);
            }
            details.add(detail);
            if ("OK".equals(listState)) {
                verified.add(instance.getBaseUrl());
                if (expectOnline && !"OK".equals(toolState)) {
                    toolPending.add(instance.getBaseUrl());
                }
            } else {
                pending.add(instance.getBaseUrl());
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("serviceNames", publishedNames);
        result.put("verified", verified);
        result.put("pending", pending);
        result.put("toolPending", toolPending);
        result.put("details", details);
        result.put("message", verifyMessage(pending, toolPending));
        return result;
    }

    private boolean containsService(JsonNode serviceList, String name) {
        JsonNode names = serviceList == null ? null : serviceList.get("serviceNames");
        if (names == null || !names.isArray()) {
            return false;
        }
        for (JsonNode n : names) {
            if (name.equals(n.asText())) {
                return true;
            }
        }
        return false;
    }

    /** 工具维度：在线时要求存在 {service}_tools_* 前缀的工具，下线时要求不存在。 */
    private String verifyTools(GatewayInstance instance, String name, boolean expectOnline) {
        try {
            JsonNode tools = internalClient.fetchTools(instance);
            boolean has = false;
            String prefix = name + ToolNameValidator.TOOLS_SEPARATOR;
            if (tools != null && tools.isArray()) {
                for (JsonNode tool : tools) {
                    JsonNode toolName = tool.get("name");
                    if (toolName != null && toolName.asText().startsWith(prefix)) {
                        has = true;
                        break;
                    }
                }
            }
            return has == expectOnline ? "OK" : "PENDING";
        } catch (Exception e) {
            return "UNKNOWN";
        }
    }

    private String verifyMessage(List<String> pending, List<String> toolPending) {
        if (!pending.isEmpty()) {
            return "部分实例清单未同步（" + pending.size() + " 个），已启用 30s 回读兜底，稍后自动收敛";
        }
        if (!toolPending.isEmpty()) {
            return "清单已生效，工具注册中（" + toolPending.size() + " 个实例），工具依赖 Nacos 服务详情";
        }
        return "全部实例已生效";
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ------------------------------------------------------------------
    // 业务元数据
    // ------------------------------------------------------------------

    private Set<String> safeOnlineNames() {
        try {
            return serviceListStore.currentServiceNames();
        } catch (Exception e) {
            log.warn("读取服务清单失败，列表状态降级为未知: {}", e.getMessage());
            return Set.of();
        }
    }

    private Map<String, ServiceBinding> bindingsOf(Collection<String> names) {
        if (names.isEmpty()) {
            return Map.of();
        }
        return bindingMapper.selectList(Wrappers.<ServiceBinding>lambdaQuery()
                        .in(ServiceBinding::getMcpServiceName, names))
                .stream().collect(Collectors.toMap(ServiceBinding::getMcpServiceName, Function.identity()));
    }

    private ServiceBinding bindingOf(String name) {
        return bindingMapper.selectOne(Wrappers.<ServiceBinding>lambdaQuery()
                .eq(ServiceBinding::getMcpServiceName, name));
    }

    private void upsertBinding(ServiceUpsertRequest request) {
        BindingDto dto = request.getBinding();
        EndpointDto endpoint = request.getEndpoint();
        ServiceBinding binding = bindingOf(request.getName());
        boolean isNew = binding == null;
        if (isNew) {
            binding = new ServiceBinding();
            binding.setMcpServiceName(request.getName());
            binding.setCreatedBy(SecurityUtils.currentEmailOrUnknown());
        }
        if (endpoint != null && "REF".equalsIgnoreCase(endpoint.getType())) {
            binding.setNamespace(StringUtils.hasText(endpoint.getNamespaceId()) ? endpoint.getNamespaceId() : "public");
            binding.setGroupName(StringUtils.hasText(endpoint.getGroupName()) ? endpoint.getGroupName() : "DEFAULT_GROUP");
            binding.setBackendServiceRef(endpoint.getServiceName());
        }
        String previousGroup = isNew ? ServiceListStore.DEFAULT_GROUP
                : ServiceListPublisher.normalizeGroup(binding.getServerGroup());
        if (dto != null) {
            binding.setOwner(StringUtils.hasText(dto.getOwner()) ? dto.getOwner()
                    : SecurityUtils.currentEmailOrUnknown());
            binding.setTags(dto.getTags() == null ? "" : dto.getTags());
            binding.setBizDesc(dto.getBizDesc() == null ? "" : dto.getBizDesc());
            binding.setServerGroup(ServiceListPublisher.normalizeGroup(dto.getServerGroup()));
        } else if (!StringUtils.hasText(binding.getServerGroup())) {
            binding.setServerGroup(ServiceListStore.DEFAULT_GROUP);
        }
        if (isNew) {
            bindingMapper.insert(binding);
        } else {
            bindingMapper.updateById(binding);
        }
        // 已上线的服务换组后需要重新发布清单，否则客户端仍在旧端点看到它
        String currentGroup = ServiceListPublisher.normalizeGroup(binding.getServerGroup());
        if (!isNew && !currentGroup.equals(previousGroup) && safeOnlineNames().contains(request.getName())) {
            try {
                serviceListStore.online(request.getName(), currentGroup);
                log.info("服务 [{}] 分组变更 {} -> {}，清单已重新发布", request.getName(), previousGroup, currentGroup);
            } catch (Exception e) {
                log.warn("服务 [{}] 分组变更后重新发布清单失败，请手动重新上线: {}", request.getName(), e.getMessage());
            }
        }
    }

    /** 服务所属虚拟 MCP Server 分组（无绑定或为空时回落 default）。 */
    private String resolveGroup(String name) {
        return safeGroup(bindingOf(name));
    }

    private ServiceListItem toListItem(McpServerDetail d, Set<String> onlineNames,
                                       Map<String, ServiceBinding> bindingMap, Map<String, Long> toolCounts) {
        ServiceListItem item = new ServiceListItem();
        item.setName(d.getName());
        item.setProtocol(d.getProtocol());
        item.setDescription(d.getDescription());
        item.setVersion(d.getVersionDetail() == null ? null : d.getVersionDetail().getVersion());
        Long resolved = toolCounts.get(d.getName());
        long toolCount = resolved != null ? resolved
                : (d.getToolCount() != null ? d.getToolCount()
                : (d.getToolSpec() == null || d.getToolSpec().getTools() == null ? 0 : d.getToolSpec().getTools().size()));
        item.setToolCount(toolCount);
        item.setAllVersions(d.getAllVersions());
        item.setStatus(onlineNames.contains(d.getName()) ? "online" : "registered");
        ServiceBinding binding = bindingMap.get(d.getName());
        if (binding != null) {
            item.setOwner(binding.getOwner());
            item.setTags(binding.getTags());
            item.setBizDesc(binding.getBizDesc());
        }
        item.setServerGroup(safeGroup(binding));
        return item;
    }

    /** 历史数据宽容处理：非法/空分组统一视为 default，避免拖垮列表。 */
    private static String safeGroup(ServiceBinding binding) {
        if (binding == null) {
            return ServiceListStore.DEFAULT_GROUP;
        }
        try {
            return ServiceListPublisher.normalizeGroup(binding.getServerGroup());
        } catch (BizException e) {
            return ServiceListStore.DEFAULT_GROUP;
        }
    }
}
