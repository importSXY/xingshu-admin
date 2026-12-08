package com.xingshu.mcp.admin.apidoc;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.xingshu.mcp.admin.apidoc.entity.ApiDocSourceConfig;
import com.xingshu.mcp.admin.apidoc.mapper.ApiDocSourceConfigMapper;
import com.xingshu.mcp.admin.audit.Audited;
import com.xingshu.mcp.admin.auth.CurrentUser;
import com.xingshu.mcp.admin.auth.SecurityUtils;
import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.CryptoUtils;
import com.xingshu.mcp.admin.common.ErrorCode;
import com.xingshu.mcp.admin.spi.ApiDocSource;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 接口文档来源配置管理：YApi / OpenAPI 等由界面创建，凭证 AES-256 加密存储。
 *
 * <p>不再依赖部署方的 YAPI_BASE_URL —— 地址、文档地址、鉴权都随配置走，
 * 保存前由对应的 {@link ApiDocSource} 做一次连通性校验。</p>
 */
@Service
@RequiredArgsConstructor
public class ApiDocSourceService {

    private final ApiDocSourceConfigMapper sourceMapper;
    private final CryptoUtils cryptoUtils;
    private final ApiDocSourceRegistry registry;

    /** 创建/更新入参。 */
    public record SourceCommand(String name,
                                String sourceType,
                                String baseUrl,
                                String specUrl,
                                String authHeader,
                                String credential) {
    }

    public List<ApiDocSourceConfig> listAll() {
        List<ApiDocSourceConfig> all = sourceMapper.selectList(
                Wrappers.<ApiDocSourceConfig>lambdaQuery().orderByAsc(ApiDocSourceConfig::getId));
        if (!SecurityUtils.requiresOwnerIsolation()) {
            return all;
        }
        // 研发且非管理员：仅见自己创建的来源，无归属数据不可见
        return all.stream().filter(s -> SecurityUtils.ownedByMe(s.getCreatedBy())).toList();
    }

    public ApiDocSourceConfig require(Long id) {
        ApiDocSourceConfig source = sourceMapper.selectById(id);
        if (source == null) {
            throw new BizException(ErrorCode.API_DOC_SOURCE_NOT_FOUND, "接口来源配置不存在: " + id);
        }
        return source;
    }

    @Audited(action = "api-doc-source.create", targetType = "api-doc-source", targetId = "#cmd.name()")
    public ApiDocSourceConfig create(SourceCommand cmd) {
        String type = normalizeType(cmd.sourceType());
        ApiDocSourceConfig source = new ApiDocSourceConfig();
        source.setName(requireName(cmd.name()));
        source.setSourceType(type);
        applyConnection(source, cmd);
        String credential = requireCredential(type, cmd.credential(), null);

        ApiDocSource impl = registry.resolve(type);
        String probe = impl.verify(source, credential);
        if (ApiDocSourceConfig.TYPE_YAPI.equals(type)) {
            source.setProjectId(parseProjectId(probe));
        }
        source.setTokenCipher(toCipher(credential));
        source.setCreatedBy(SecurityUtils.currentEmailOrUnknown());
        sourceMapper.insert(source);
        return source;
    }

    @Audited(action = "api-doc-source.update", targetType = "api-doc-source", targetId = "#id")
    public ApiDocSourceConfig update(Long id, SourceCommand cmd) {
        ApiDocSourceConfig source = require(id);
        checkManageable(source);
        if (cmd.name() != null && !cmd.name().isBlank()) {
            source.setName(cmd.name().trim());
        }
        String type = cmd.sourceType() == null || cmd.sourceType().isBlank()
                ? normalizeType(source.getSourceType()) : normalizeType(cmd.sourceType());
        source.setSourceType(type);
        applyConnection(source, cmd);

        String plain = toPlain(source.getTokenCipher());
        String credential = requireCredential(type, cmd.credential(), plain);
        ApiDocSource impl = registry.resolve(type);
        String probe = impl.verify(source, credential);
        if (ApiDocSourceConfig.TYPE_YAPI.equals(type)) {
            source.setProjectId(parseProjectId(probe));
        } else {
            source.setProjectId(null);
        }
        if (cmd.credential() != null && !cmd.credential().isBlank()) {
            source.setTokenCipher(toCipher(credential));
        }
        sourceMapper.updateById(source);
        return source;
    }

    @Audited(action = "api-doc-source.delete", targetType = "api-doc-source", targetId = "#id")
    public void delete(Long id) {
        checkManageable(require(id));
        sourceMapper.deleteById(id);
    }

    /**
     * 连通性测试：不落库，仅用当前入参拉一次来源信息。
     * 编辑场景未填新凭证时，回落到已保存的凭证，避免「留空不修改」时测试失败。
     */
    public String test(SourceCommand cmd, Long existingId) {
        String type = normalizeType(cmd.sourceType());
        ApiDocSourceConfig probe = new ApiDocSourceConfig();
        probe.setSourceType(type);
        applyConnection(probe, cmd);
        String credential = cmd.credential();
        if ((credential == null || credential.isBlank()) && existingId != null) {
            credential = toPlain(require(existingId).getTokenCipher());
        }
        return registry.resolve(type).verify(probe, credential == null ? "" : credential);
    }

    // ------------------------------------------------------------------

    private void applyConnection(ApiDocSourceConfig source, SourceCommand cmd) {
        String type = normalizeType(source.getSourceType());
        if (cmd.baseUrl() != null) {
            source.setBaseUrl(cmd.baseUrl().trim());
        }
        if (cmd.specUrl() != null) {
            source.setSpecUrl(cmd.specUrl().trim());
        }
        if (cmd.authHeader() != null) {
            source.setAuthHeader(cmd.authHeader().trim());
        }
        if (ApiDocSourceConfig.TYPE_YAPI.equals(type)) {
            if (source.getBaseUrl() == null || source.getBaseUrl().isBlank()) {
                throw new BizException(ErrorCode.VALIDATION_ERROR, "YApi 地址不能为空");
            }
            source.setSpecUrl("");
            source.setAuthHeader("");
        } else if (source.getSpecUrl() == null || source.getSpecUrl().isBlank()) {
            throw new BizException(ErrorCode.VALIDATION_ERROR,
                    "OpenAPI 文档地址不能为空，例如 https://api.example.com/v3/api-docs");
        }
    }

    private String requireCredential(String type, String credential, String existingPlain) {
        if (ApiDocSourceConfig.TYPE_YAPI.equals(type)) {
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
            return ApiDocSourceConfig.TYPE_YAPI;
        }
        String upper = sourceType.trim().toUpperCase(java.util.Locale.ROOT);
        if (!upper.equals(ApiDocSourceConfig.TYPE_YAPI) && !upper.equals(ApiDocSourceConfig.TYPE_OPENAPI)) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "不支持的来源类型: " + sourceType);
        }
        return upper;
    }

    private Long parseProjectId(String probe) {
        try {
            return Long.valueOf(probe);
        } catch (NumberFormatException e) {
            throw new BizException(ErrorCode.API_DOC_ERROR, "YApi 返回的项目 ID 非法: " + probe);
        }
    }

    private String toCipher(String plain) {
        return (plain == null || plain.isBlank()) ? "" : cryptoUtils.encrypt(plain);
    }

    private String toPlain(String cipher) {
        return (cipher == null || cipher.isBlank()) ? "" : cryptoUtils.decrypt(cipher);
    }

    /** 管理员可维护全部来源；研发仅能改删自己创建的（createdBy 为创建人邮箱） */
    private void checkManageable(ApiDocSourceConfig source) {
        CurrentUser me = SecurityUtils.currentUser();
        if (me.hasRole("ADMIN")) {
            return;
        }
        if (source.getCreatedBy() == null || !source.getCreatedBy().equalsIgnoreCase(me.email())) {
            throw new BizException(ErrorCode.FORBIDDEN, "仅创建人或管理员可维护该来源");
        }
    }
}
