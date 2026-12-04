package com.xingshu.mcp.admin.yapi;

import com.fasterxml.jackson.databind.JsonNode;
import com.xingshu.mcp.admin.common.Result;
import com.xingshu.mcp.admin.yapi.entity.YapiProject;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * YApi 配置与导入端点（03 篇 §5.1）。配置写操作仅 admin，导入/发布 developer+。
 */
@RestController
@RequestMapping("/api/v1/yapi")
@RequiredArgsConstructor
public class YapiController {

    private final YapiProjectService projectService;
    private final YapiImportService importService;
    private final YapiBrowseService browseService;
    private final ApiDocSourceRegistry registry;

    // ------------------------------------------------------------------
    // 项目配置
    // ------------------------------------------------------------------

    @GetMapping("/projects")
    public Result<List<YapiProject>> listProjects() {
        List<YapiProject> projects = projectService.listAll();
        for (YapiProject p : projects) {
            boolean configured = p.getTokenCipher() != null && !p.getTokenCipher().isBlank();
            p.setTokenMask(configured ? "已配置" : "未配置");
        }
        return Result.ok(projects);
    }

    /** 支持的来源类型（前端下拉数据源，含实现自述）。 */
    @GetMapping("/source-types")
    public Result<List<String>> sourceTypes() {
        return Result.ok(registry.supportedTypes());
    }

    @PostMapping("/projects")
    @PreAuthorize("hasAnyRole('ADMIN','DEVELOPER')")
    public Result<YapiProject> createProject(@Valid @RequestBody ProjectRequest request) {
        return Result.ok(projectService.create(request.toCommand()));
    }

    /** 连通性测试：只拉取来源信息，不落库（用于表单「测试连接」）。 */
    @PostMapping("/projects/test")
    @PreAuthorize("hasAnyRole('ADMIN','DEVELOPER')")
    public Result<Map<String, Object>> testProject(@Valid @RequestBody ProjectRequest request) {
        String probe = projectService.test(request.toCommand(), request.getId());
        return Result.ok(Map.of("ok", true, "source", probe));
    }

    /* 改/删：入口放开到研发，服务层再校验「管理员或创建人」 */
    @PutMapping("/projects/{id}")
    @PreAuthorize("hasAnyRole('ADMIN','DEVELOPER')")
    public Result<YapiProject> updateProject(@PathVariable Long id, @Valid @RequestBody ProjectRequest request) {
        return Result.ok(projectService.update(id, request.toCommand()));
    }

    @DeleteMapping("/projects/{id}")
    @PreAuthorize("hasAnyRole('ADMIN','DEVELOPER')")
    public Result<Void> deleteProject(@PathVariable Long id) {
        projectService.delete(id);
        return Result.ok();
    }

    // ------------------------------------------------------------------
    // 接口浏览
    // ------------------------------------------------------------------

    /** 分组树（含子分组与各分组接口数量，已做字段映射）。 */
    @GetMapping("/projects/{id}/cats")
    public Result<List<Map<String, Object>>> cats(@PathVariable Long id) {
        return Result.ok(browseService.catTree(id));
    }

    /** 全量接口列表（自动翻页；catId 缺省返回项目全量）。 */
    @GetMapping("/projects/{id}/interfaces")
    public Result<List<Map<String, Object>>> interfaces(@PathVariable Long id,
                                                        @RequestParam(required = false) Long catId) {
        return Result.ok(browseService.interfaces(id, catId));
    }

    // ------------------------------------------------------------------
    // 导入草稿
    // ------------------------------------------------------------------

    /** 批量拉详情 → 生成草稿（DRAFT）。 */
    @PostMapping("/import/drafts")
    @PreAuthorize("hasAnyRole('ADMIN','DEVELOPER')")
    public Result<Map<String, Object>> createDraft(@Valid @RequestBody CreateDraftRequest request) {
        return Result.ok(importService.createDraft(request.getProjectId(), request.getInterfaceIds()));
    }

    @GetMapping("/import/drafts/{id}")
    public Result<Map<String, Object>> getDraft(@PathVariable Long id) {
        return Result.ok(importService.getDraft(id));
    }

    /** 编辑草稿（DRAFT 状态）。 */
    @PutMapping("/import/drafts/{id}")
    @PreAuthorize("hasAnyRole('ADMIN','DEVELOPER')")
    public Result<Void> updateDraft(@PathVariable Long id, @RequestBody JsonNode draftContent) {
        importService.updateDraft(id, draftContent);
        return Result.ok();
    }

    /** 发布草稿 → 目标 MCP 服务。 */
    @PostMapping("/import/drafts/{id}/publish")
    @PreAuthorize("hasAnyRole('ADMIN','DEVELOPER')")
    public Result<Map<String, Object>> publishDraft(@PathVariable Long id,
                                                    @Valid @RequestBody PublishDraftRequest request) {
        return Result.ok(importService.publishDraft(id, request.getTargetMcpService(),
                request.isOverrideConflicts(), request.getSelectedToolNames()));
    }

    // ------------------------------------------------------------------
    // DTO
    // ------------------------------------------------------------------

    @Data
    public static class ProjectRequest {
        /** 编辑时的目标 ID（仅连通性测试用，复用已存凭证） */
        private Long id;
        /** 创建必填；更新留空表示不修改 */
        private String name;
        /** YAPI / OPENAPI，缺省按 YAPI（兼容存量） */
        private String sourceType;
        /** 服务地址：YApi 站点或目标服务根地址 */
        private String baseUrl;
        /** OpenAPI 文档地址（sourceType=OPENAPI 必填） */
        private String specUrl;
        /** 鉴权头名称，如 Authorization / X-API-Key */
        private String authHeader;
        /** 凭证明文：YApi token 或 OpenAPI 鉴权值；更新时留空表示不更换 */
        private String credential;
        /** 兼容旧调用的 token 字段 */
        private String token;

        YapiProjectService.ProjectCommand toCommand() {
            String plain = (credential != null && !credential.isBlank()) ? credential : token;
            return new YapiProjectService.ProjectCommand(name, sourceType, baseUrl, specUrl, authHeader, plain);
        }
    }

    @Data
    public static class CreateDraftRequest {
        @NotNull
        private Long projectId;
        @NotEmpty
        private List<Long> interfaceIds;
    }

    @Data
    public static class PublishDraftRequest {
        @NotBlank
        private String targetMcpService;
        /** 同名工具覆盖开关（前端确认对话框勾选） */
        private boolean overrideConflicts;
        /** 仅发布选中工具（可选） */
        private List<String> selectedToolNames;
    }
}
