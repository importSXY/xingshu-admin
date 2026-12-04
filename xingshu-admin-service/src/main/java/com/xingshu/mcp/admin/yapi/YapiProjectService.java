package com.xingshu.mcp.admin.yapi;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.xingshu.mcp.admin.audit.Audited;
import com.xingshu.mcp.admin.auth.CurrentUser;
import com.xingshu.mcp.admin.auth.SecurityUtils;
import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.CryptoUtils;
import com.xingshu.mcp.admin.common.ErrorCode;
import com.xingshu.mcp.admin.spi.ApiDocSource;
import com.xingshu.mcp.admin.yapi.entity.YapiProject;
import com.xingshu.mcp.admin.yapi.mapper.YapiProjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 接口来源配置管理：YApi / OpenAPI 等由界面创建，凭证 AES-256 加密存储。
 *
 * <p>不再依赖部署方的 YAPI_BASE_URL —— 地址、文档地址、鉴权都随配置走，
 * 保存前由对应的 {@link ApiDocSource} 做一次连通性校验。</p>
 */
@Service
@RequiredArgsConstructor
public class YapiProjectService {

    private final YapiProjectMapper projectMapper;
    private final CryptoUtils cryptoUtils;
    private final ApiDocSourceRegistry registry;

    /** 创建/更新入参。 */
    public record ProjectCommand(String name,
                                 String sourceType,
                                 String baseUrl,
                                 String specUrl,
                                 String authHeader,
                                 String credential) {
    }

    public List<YapiProject> listAll() {
        List<YapiProject> all = projectMapper.selectList(
                Wrappers.<YapiProject>lambdaQuery().orderByAsc(YapiProject::getId));
        if (!SecurityUtils.requiresOwnerIsolation()) {
            return all;
        }
        // 研发且非管理员：仅见自己创建的项目，无归属数据不可见
        return all.stream().filter(p -> SecurityUtils.ownedByMe(p.getCreatedBy())).toList();
    }

    public YapiProject require(Long id) {
        YapiProject project = projectMapper.selectById(id);
        if (project == null) {
            throw new BizException(ErrorCode.YAPI_PROJECT_NOT_FOUND, "接口来源配置不存在: " + id);
        }
        return project;
    }

    @Audited(action = "yapi.project.create", targetType = "yapi-project", targetId = "#cmd.name()")
    public YapiProject create(ProjectCommand cmd) {
        String type = normalizeType(cmd.sourceType());
        YapiProject project = new YapiProject();
        project.setName(requireName(cmd.name()));
        project.setSourceType(type);
        applyConnection(project, cmd);
        String credential = requireCredential(type, cmd.credential(), null);

        ApiDocSource source = registry.resolve(type);
        String probe = source.verify(project, credential);
        if (YapiProject.TYPE_YAPI.equals(type)) {
            project.setProjectId(parseProjectId(probe));
        }
        project.setTokenCipher(toCipher(credential));
        project.setCreatedBy(SecurityUtils.currentEmailOrUnknown());
        projectMapper.insert(project);
        return project;
    }

    @Audited(action = "yapi.project.update", targetType = "yapi-project", targetId = "#id")
    public YapiProject update(Long id, ProjectCommand cmd) {
        YapiProject project = require(id);
        checkManageable(project);
        if (cmd.name() != null && !cmd.name().isBlank()) {
            project.setName(cmd.name().trim());
        }
        String type = cmd.sourceType() == null || cmd.sourceType().isBlank()
                ? normalizeType(project.getSourceType()) : normalizeType(cmd.sourceType());
        project.setSourceType(type);
        applyConnection(project, cmd);

        String plain = toPlain(project.getTokenCipher());
        String credential = requireCredential(type, cmd.credential(), plain);
        ApiDocSource source = registry.resolve(type);
        String probe = source.verify(project, credential);
        if (YapiProject.TYPE_YAPI.equals(type)) {
            project.setProjectId(parseProjectId(probe));
        } else {
            project.setProjectId(null);
        }
        if (cmd.credential() != null && !cmd.credential().isBlank()) {
            project.setTokenCipher(toCipher(credential));
        }
        projectMapper.updateById(project);
        return project;
    }

    @Audited(action = "yapi.project.delete", targetType = "yapi-project", targetId = "#id")
    public void delete(Long id) {
        checkManageable(require(id));
        projectMapper.deleteById(id);
    }

    /**
     * 连通性测试：不落库，仅用当前入参拉一次来源信息。
     * 编辑场景未填新凭证时，回落到已保存的凭证，避免「留空不修改」时测试失败。
     */
    public String test(ProjectCommand cmd, Long existingId) {
        String type = normalizeType(cmd.sourceType());
        YapiProject probe = new YapiProject();
        probe.setSourceType(type);
        applyConnection(probe, cmd);
        String credential = cmd.credential();
        if ((credential == null || credential.isBlank()) && existingId != null) {
            credential = toPlain(require(existingId).getTokenCipher());
        }
        return registry.resolve(type).verify(probe, credential == null ? "" : credential);
    }

    // ------------------------------------------------------------------

    private void applyConnection(YapiProject project, ProjectCommand cmd) {
        String type = normalizeType(project.getSourceType());
        if (cmd.baseUrl() != null) {
            project.setBaseUrl(cmd.baseUrl().trim());
        }
        if (cmd.specUrl() != null) {
            project.setSpecUrl(cmd.specUrl().trim());
        }
        if (cmd.authHeader() != null) {
            project.setAuthHeader(cmd.authHeader().trim());
        }
        if (YapiProject.TYPE_YAPI.equals(type)) {
            if (project.getBaseUrl() == null || project.getBaseUrl().isBlank()) {
                throw new BizException(ErrorCode.VALIDATION_ERROR, "YApi 地址不能为空");
            }
            project.setSpecUrl("");
            project.setAuthHeader("");
        } else if (project.getSpecUrl() == null || project.getSpecUrl().isBlank()) {
            throw new BizException(ErrorCode.VALIDATION_ERROR,
                    "OpenAPI 文档地址不能为空，例如 https://api.example.com/v3/api-docs");
        }
    }

    private String requireCredential(String type, String credential, String existingPlain) {
        if (YapiProject.TYPE_YAPI.equals(type)) {
            String effective = (credential == null || credential.isBlank()) ? existingPlain : credential;
            if (effective == null || effective.isBlank()) {
                throw new BizException(ErrorCode.VALIDATION_ERROR, "YApi token 不能为空");
            }
            return effective;
        }
        return credential == null || credential.isBlank() ? (existingPlain == null ? "" : existingPlain)
                : credential;
    }

    private String requireName(String name) {
        if (name == null || name.isBlank()) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "来源名称不能为空");
        }
        return name.trim();
    }

    private String normalizeType(String sourceType) {
        if (sourceType == null || sourceType.isBlank()) {
            return YapiProject.TYPE_YAPI;
        }
        String upper = sourceType.trim().toUpperCase(java.util.Locale.ROOT);
        if (!upper.equals(YapiProject.TYPE_YAPI) && !upper.equals(YapiProject.TYPE_OPENAPI)) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "不支持的来源类型: " + sourceType);
        }
        return upper;
    }

    private Long parseProjectId(String probe) {
        try {
            return Long.valueOf(probe);
        } catch (NumberFormatException e) {
            throw new BizException(ErrorCode.YAPI_ERROR, "YApi 返回的项目 ID 非法: " + probe);
        }
    }

    private String toCipher(String plain) {
        return (plain == null || plain.isBlank()) ? "" : cryptoUtils.encrypt(plain);
    }

    private String toPlain(String cipher) {
        return (cipher == null || cipher.isBlank()) ? "" : cryptoUtils.decrypt(cipher);
    }

    /** 管理员可维护全部项目；研发仅能改删自己创建的（createdBy 为创建人邮箱） */
    private void checkManageable(YapiProject project) {
        CurrentUser me = SecurityUtils.currentUser();
        if (me.hasRole("ADMIN")) {
            return;
        }
        if (project.getCreatedBy() == null || !project.getCreatedBy().equalsIgnoreCase(me.email())) {
            throw new BizException(ErrorCode.FORBIDDEN, "仅创建人或管理员可维护该项目");
        }
    }
}
