package com.xingshu.mcp.admin.apidoc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xingshu.mcp.admin.audit.Audited;
import com.xingshu.mcp.admin.auth.SecurityUtils;
import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.ErrorCode;
import com.xingshu.mcp.admin.common.ToolNameValidator;
import com.xingshu.mcp.admin.nacos.model.NacosMcpModels.McpServerDetail;
import com.xingshu.mcp.admin.nacos.model.NacosMcpModels.Tool;
import com.xingshu.mcp.admin.nacos.model.NacosMcpModels.ToolMeta;
import com.xingshu.mcp.admin.nacos.model.NacosMcpModels.ToolSpecification;
import com.xingshu.mcp.admin.service.EndpointSpecResolver;
import com.xingshu.mcp.admin.service.TemplateShape;
import com.xingshu.mcp.admin.service.TemplateValidator;
import com.xingshu.mcp.admin.service.ToolDescriptionService;
import com.xingshu.mcp.admin.service.dto.ServiceModels.ToolDescriptionParts;
import com.xingshu.mcp.admin.service.dto.TemplateValidateModels.ValidateResult;
import com.xingshu.mcp.admin.spi.ApiDocSource;
import com.xingshu.mcp.admin.spi.McpRegistry;
import com.xingshu.mcp.admin.apidoc.entity.ImportDraft;
import com.xingshu.mcp.admin.apidoc.entity.ApiDocSourceConfig;
import com.xingshu.mcp.admin.apidoc.mapper.ImportDraftMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 接口文档导入管线（03 篇 §5.3），来源类型无关：
 * 生成草稿（DRAFT）→ 编辑确认 → 发布到目标 MCP 服务（增量合并 + update(latest=true)）→ PUBLISHED。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ApiDocImportService {

    private final ApiDocSourceRegistry registry;
    private final ApiDocToolMapper toolMapper;
    private final ApiDocSourceService sourceService;
    private final ImportDraftMapper draftMapper;
    private final McpRegistry mcpRegistry;
    private final EndpointSpecResolver endpointSpecResolver;
    private final TemplateValidator templateValidator;
    private final ToolDescriptionService toolDescriptionService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 批量拉取接口详情并生成草稿（DRAFT）。
     */
    @Audited(action = "draft.create", targetType = "draft", targetId = "#sourceId")
    public Map<String, Object> createDraft(Long sourceId, List<Long> interfaceIds) {
        ApiDocSourceConfig source = sourceService.require(sourceId);
        if (interfaceIds == null || interfaceIds.isEmpty()) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "interfaceIds 不能为空");
        }
        ApiDocSource apiDocSource = registry.resolve(source.getSourceType());
        List<Map<String, Object>> tools = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        Set<String> usedNames = new LinkedHashSet<>();
        for (Long interfaceId : interfaceIds) {
            try {
                JsonNode detail = apiDocSource.getInterface(source, interfaceId);
                Map<String, Object> toolDraft = toolMapper.toToolDraft(detail);
                String name = toolMapper.dedup((String) toolDraft.get("name"), usedNames);
                toolDraft.put("name", name);
                usedNames.add(name);
                tools.add(toolDraft);
            } catch (Exception e) {
                warnings.add("接口 " + interfaceId + " 获取失败: " + e.getMessage());
            }
        }
        if (tools.isEmpty()) {
            throw new BizException(ErrorCode.API_DOC_ERROR, "没有可导入的接口");
        }

        ImportDraft draft = new ImportDraft();
        draft.setSourceId(sourceId);
        draft.setStatus(ImportDraft.STATUS_DRAFT);
        draft.setCreatedBy(SecurityUtils.currentEmailOrUnknown());
        Map<String, Object> draftJson = new LinkedHashMap<>();
        draftJson.put("tools", tools);
        draftJson.put("warnings", warnings);
        try {
            draft.setDraftJson(objectMapper.writeValueAsString(draftJson));
        } catch (Exception e) {
            throw new BizException(ErrorCode.SYSTEM_ERROR, "草稿序列化失败");
        }
        draftMapper.insert(draft);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("draftId", draft.getId());
        result.put("toolCount", tools.size());
        result.put("warnings", warnings);
        return result;
    }

    /**
     * 查询草稿。
     */
    public Map<String, Object> getDraft(Long draftId) {
        ImportDraft draft = requireDraft(draftId);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", draft.getId());
        view.put("sourceId", draft.getSourceId());
        view.put("targetMcpService", draft.getTargetMcpService());
        view.put("status", draft.getStatus());
        view.put("createdBy", draft.getCreatedBy());
        view.put("createdAt", draft.getCreatedAt());
        view.put("updatedAt", draft.getUpdatedAt());
        view.put("draft", parseDraftJson(draft));
        return view;
    }

    /**
     * 编辑草稿（仅 DRAFT 状态可编辑）。
     */
    @Audited(action = "draft.update", targetType = "draft", targetId = "#draftId")
    public void updateDraft(Long draftId, JsonNode draftContent) {
        ImportDraft draft = requireDraft(draftId);
        requireDraftStatus(draft);
        try {
            draft.setDraftJson(objectMapper.writeValueAsString(draftContent));
        } catch (Exception e) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "草稿内容序列化失败");
        }
        draftMapper.updateById(draft);
    }

    /**
     * 发布草稿：toolSpecification 增量合并 + update(latest=true)。
     * 同名工具：overrideConflicts=false 跳过；true 覆盖。
     */
    @Audited(action = "draft.publish", targetType = "draft",
            targetId = "#draftId + '->' + #targetMcpService")
    public Map<String, Object> publishDraft(Long draftId, String targetMcpService,
                                            boolean overrideConflicts, List<String> selectedToolNames) {
        ImportDraft draft = requireDraft(draftId);
        requireDraftStatus(draft);
        if (targetMcpService == null || targetMcpService.isBlank()) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "目标 MCP 服务不能为空");
        }
        McpServerDetail detail = mcpRegistry.get(targetMcpService, null);
        if (detail == null || detail.getName() == null) {
            throw new BizException(ErrorCode.NACOS_NOT_FOUND, "目标 MCP 服务不存在: " + targetMcpService);
        }

        List<Map<String, Object>> draftTools = draftToolsOf(draft);
        if (selectedToolNames != null && !selectedToolNames.isEmpty()) {
            Set<String> selected = new LinkedHashSet<>(selectedToolNames);
            draftTools = draftTools.stream()
                    .filter(t -> selected.contains(String.valueOf(t.get("name"))))
                    .toList();
        }
        if (draftTools.isEmpty()) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "没有可发布的工具");
        }

        ToolSpecification ts = detail.getToolSpec();
        if (ts == null) {
            ts = new ToolSpecification();
        }
        if (ts.getTools() == null) {
            ts.setTools(new ArrayList<>());
        }
        if (ts.getToolsMeta() == null) {
            ts.setToolsMeta(new HashMap<>());
        }

        List<String> success = new ArrayList<>();
        List<String> overridden = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        List<String> failed = new ArrayList<>();
        // 结构化描述随工具一起落库，Nacos 更新成功后再写，避免脏数据
        Map<String, ToolDescriptionParts> partsToSave = new LinkedHashMap<>();

        for (Map<String, Object> draftTool : draftTools) {
            String toolName = String.valueOf(draftTool.get("name"));
            try {
                ToolNameValidator.validate(toolName);
                @SuppressWarnings("unchecked")
                Map<String, Object> requestTemplate = (Map<String, Object>) draftTool.get("requestTemplate");
                @SuppressWarnings("unchecked")
                Map<String, Object> inputSchema = (Map<String, Object>) draftTool.get("inputSchema");
                ValidateResult validate = templateValidator.validate(requestTemplate, inputSchema);
                if (!validate.isValid()) {
                    failed.add(toolName + ": " + String.join("；", validate.getErrors()));
                    continue;
                }

                ToolDescriptionParts parts = partsOf(draftTool);
                String composed = toolDescriptionService.compose(parts);
                Tool tool = new Tool();
                tool.setName(toolName);
                tool.setDescription(composed != null ? composed
                        : String.valueOf(draftTool.getOrDefault("description", "")));
                tool.setInputSchema(inputSchema);
                ToolMeta meta = new ToolMeta();
                meta.setEnabled(true);
                meta.setTemplates(Map.of("json-go-template", TemplateShape.wrap(requestTemplate)));

                int existingIndex = indexOf(ts.getTools(), toolName);
                if (existingIndex >= 0) {
                    if (!overrideConflicts) {
                        skipped.add(toolName);
                        continue;
                    }
                    ts.getTools().set(existingIndex, tool);
                    ts.getToolsMeta().put(toolName, meta);
                    overridden.add(toolName);
                } else {
                    ts.getTools().add(tool);
                    ts.getToolsMeta().put(toolName, meta);
                    success.add(toolName);
                }
                if (parts != null) {
                    partsToSave.put(toolName, parts);
                }
            } catch (BizException e) {
                failed.add(toolName + ": " + e.getMessage());
            }
        }

        if (!success.isEmpty() || !overridden.isEmpty()) {
            mcpRegistry.update(buildServerSpec(detail), ts, endpointSpecResolver.requireForUpdate(detail), true);
            partsToSave.forEach((tool, parts) ->
                    toolDescriptionService.save(targetMcpService, tool, parts, "apidoc"));
        }
        draft.setStatus(ImportDraft.STATUS_PUBLISHED);
        draft.setTargetMcpService(targetMcpService);
        draftMapper.updateById(draft);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("targetMcpService", targetMcpService);
        result.put("success", success);
        result.put("overridden", overridden);
        result.put("skipped", skipped);
        result.put("failed", failed);
        return result;
    }

    // ------------------------------------------------------------------

    private ImportDraft requireDraft(Long draftId) {
        ImportDraft draft = draftMapper.selectById(draftId);
        if (draft == null) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "草稿不存在: " + draftId);
        }
        return draft;
    }

    private void requireDraftStatus(ImportDraft draft) {
        if (!ImportDraft.STATUS_DRAFT.equals(draft.getStatus())) {
            throw new BizException(ErrorCode.DRAFT_STATE_INVALID,
                    "草稿已发布（PUBLISHED），不可再编辑/发布");
        }
    }

    private JsonNode parseDraftJson(ImportDraft draft) {
        try {
            return objectMapper.readTree(draft.getDraftJson());
        } catch (Exception e) {
            return objectMapper.createObjectNode();
        }
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> draftToolsOf(ImportDraft draft) {
        JsonNode json = parseDraftJson(draft);
        JsonNode tools = json.path("tools");
        List<Map<String, Object>> result = new ArrayList<>();
        if (tools.isArray()) {
            for (JsonNode tool : tools) {
                result.add(objectMapper.convertValue(tool, Map.class));
            }
        }
        return result;
    }

    private int indexOf(List<Tool> tools, String name) {
        for (int i = 0; i < tools.size(); i++) {
            if (name.equals(tools.get(i).getName())) {
                return i;
            }
        }
        return -1;
    }

    /** 草稿里的结构化描述片段，缺省返回 null（回退到成品 description）。 */
    private ToolDescriptionParts partsOf(Map<String, Object> draftTool) {
        Object raw = draftTool.get("descriptionParts");
        if (!(raw instanceof Map<?, ?>)) {
            return null;
        }
        return objectMapper.convertValue(raw, ToolDescriptionParts.class);
    }

    private com.xingshu.mcp.admin.nacos.model.NacosMcpModels.ServerSpecification buildServerSpec(McpServerDetail d) {
        var spec = new com.xingshu.mcp.admin.nacos.model.NacosMcpModels.ServerSpecification();
        spec.setId(d.getId());
        spec.setName(d.getName());
        spec.setProtocol(d.getProtocol());
        spec.setFrontProtocol(d.getFrontProtocol());
        spec.setDescription(d.getDescription());
        spec.setNamespaceId(d.getNamespaceId());
        spec.setRemoteServerConfig(d.getRemoteServerConfig());
        spec.setVersionDetail(d.getVersionDetail());
        return spec;
    }
}
