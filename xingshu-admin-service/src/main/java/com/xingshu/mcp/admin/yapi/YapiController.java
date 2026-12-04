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

    // ------------------------------------------------------------------
    // 项目配置
    // ------------------------------------------------------------------

    @GetMapping("/projects")
    public Result<List<YapiProject>> listProjects() {
        return Result.ok(projectService.listAll());
    }

    @PostMapping("/projects")
    @PreAuthorize("hasAnyRole('ADMIN','DEVELOPER')")
    public Result<YapiProject> createProject(@Valid @RequestBody ProjectRequest request) {
        return Result.ok(projectService.create(request.getName(), request.getToken()));
    }

    /* 改/删：入口放开到研发，服务层再校验「管理员或创建人」 */
    @PutMapping("/projects/{id}")
    @PreAuthorize("hasAnyRole('ADMIN','DEVELOPER')")
    public Result<YapiProject> updateProject(@PathVariable Long id, @Valid @RequestBody ProjectRequest request) {
        return Result.ok(projectService.update(id, request.getName(), request.getToken()));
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
        /** 创建必填；更新留空表示不修改 */
        private String name;
        /** 创建必填；更新时留空表示不更换 token。baseUrl 固定、projectId 由 token 反查，均不再入参 */
        private String token;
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
