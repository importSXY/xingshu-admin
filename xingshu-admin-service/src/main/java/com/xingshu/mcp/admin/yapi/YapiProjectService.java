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
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * YApi 项目配置管理（token AES-256 加密存储）。
 */
@Service
@RequiredArgsConstructor
public class YapiProjectService {

    /** YApi 服务地址，由部署方通过 xingshu.yapi.base-url 配置（前端不再让填） */
    @Value("${xingshu.yapi.base-url:}")
    private String yapiBaseUrl;

    private final YapiProjectMapper projectMapper;
    private final CryptoUtils cryptoUtils;
    private final ApiDocSource apiDocSource;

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
            throw new BizException(ErrorCode.YAPI_PROJECT_NOT_FOUND, "YApi 项目配置不存在: " + id);
        }
        return project;
    }

    @Audited(action = "yapi.project.create", targetType = "yapi-project", targetId = "#name")
    public YapiProject create(String name, String tokenPlain) {
        if (name == null || name.isBlank() || tokenPlain == null || tokenPlain.isBlank()) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "项目名与 token 必填");
        }
        String baseUrl = requireBaseUrl();
        YapiProject project = new YapiProject();
        project.setName(name);
        project.setBaseUrl(baseUrl);
        // token 即项目凭证，反查 project_id，同时完成连通性校验
        project.setProjectId(apiDocSource.fetchProjectId(baseUrl, tokenPlain));
        project.setTokenCipher(cryptoUtils.encrypt(tokenPlain));
        project.setCreatedBy(SecurityUtils.currentEmailOrUnknown());
        projectMapper.insert(project);
        return project;
    }

    @Audited(action = "yapi.project.update", targetType = "yapi-project", targetId = "#id")
    public YapiProject update(Long id, String name, String tokenPlain) {
        YapiProject project = require(id);
        checkManageable(project);
        if (name != null && !name.isBlank()) {
            project.setName(name);
        }
        // 历史数据一并收敛到配置地址（null 字段 updateById 不更新，需显式 set）
        String baseUrl = requireBaseUrl();
        project.setBaseUrl(baseUrl);
        if (tokenPlain != null && !tokenPlain.isBlank()) {
            // token 换了所属项目可能变化，需重新反查
            project.setProjectId(apiDocSource.fetchProjectId(baseUrl, tokenPlain));
            project.setTokenCipher(cryptoUtils.encrypt(tokenPlain));
        }
        projectMapper.updateById(project);
        return project;
    }

    @Audited(action = "yapi.project.delete", targetType = "yapi-project", targetId = "#id")
    public void delete(Long id) {
        checkManageable(require(id));
        projectMapper.deleteById(id);
    }

    /** 部署方必须配置 YApi 地址，避免把外部服务域名写死在代码里。 */
    private String requireBaseUrl() {
        if (yapiBaseUrl == null || yapiBaseUrl.isBlank()) {
            throw new BizException(ErrorCode.API_DOC_SOURCE_UNAVAILABLE,
                    "未配置 YApi 地址，请设置环境变量 YAPI_BASE_URL（对应 xingshu.yapi.base-url）");
        }
        return yapiBaseUrl;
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
