package com.xingshu.mcp.admin.system.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.xingshu.mcp.admin.audit.Audited;
import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.ErrorCode;
import com.xingshu.mcp.admin.debug.McpClientManager;
import com.xingshu.mcp.admin.system.entity.GatewayInstance;
import com.xingshu.mcp.admin.system.mapper.GatewayInstanceMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.List;

/**
 * 网关实例管理（监控轮询与在线调试目标）。
 *
 * <p>内部令牌是实例属性：每个网关在自己配置文件里定义各自的令牌，管理端登记后
 * 出站调用按实例取用，因此一套后台可以管理多把不同令牌的网关。</p>
 */
@Service
@RequiredArgsConstructor
public class GatewayInstanceService {

    private final GatewayInstanceMapper instanceMapper;
    private final InstanceTokenService tokenService;
    private final McpClientManager mcpClientManager;

    public List<GatewayInstance> listAll() {
        return instanceMapper.selectList(Wrappers.<GatewayInstance>lambdaQuery()
                        .orderByAsc(GatewayInstance::getId))
                .stream()
                .map(this::masked)
                .toList();
    }

    public List<GatewayInstance> listEnabled() {
        return instanceMapper.selectList(Wrappers.<GatewayInstance>lambdaQuery()
                .eq(GatewayInstance::getStatus, "ENABLED")
                .orderByAsc(GatewayInstance::getId));
    }

    public GatewayInstance require(Long id) {
        GatewayInstance instance = instanceMapper.selectById(id);
        if (instance == null) {
            throw new BizException(ErrorCode.GATEWAY_INSTANCE_NOT_FOUND, "网关实例不存在: " + id);
        }
        return instance;
    }

    @Audited(action = "instance.create", targetType = "instance", targetId = "#instance.baseUrl")
    public GatewayInstance create(GatewayInstance instance, String plainToken) {
        String token = tokenService.requirePlain(plainToken);
        instance.setId(null);
        instance.setInternalTokenCipher(tokenService.encrypt(token));
        instance.setInternalTokenHint(tokenService.hint(token));
        instanceMapper.insert(instance);
        tokenService.invalidate();
        return masked(instance);
    }

    /**
     * 更新实例。{@code plainToken} 为空表示沿用原令牌，避免「编辑地址时必须重填令牌」。
     */
    @Audited(action = "instance.update", targetType = "instance", targetId = "#id")
    public GatewayInstance update(Long id, GatewayInstance instance, String plainToken) {
        require(id);
        instance.setId(id);
        if (StringUtils.hasText(plainToken)) {
            String token = tokenService.requirePlain(plainToken);
            instance.setInternalTokenCipher(tokenService.encrypt(token));
            instance.setInternalTokenHint(tokenService.hint(token));
        } else {
            // null 字段不参与 updateById，密文与指纹因此保持原值
            instance.setInternalTokenCipher(null);
            instance.setInternalTokenHint(null);
        }
        instanceMapper.updateById(instance);
        tokenService.invalidate();
        // 地址或令牌可能已变：旧调试连接仍带着上一把令牌，必须释放后重建
        mcpClientManager.evict(id);
        return masked(require(id));
    }

    @Audited(action = "instance.delete", targetType = "instance", targetId = "#id")
    public void delete(Long id) {
        require(id);
        instanceMapper.deleteById(id);
        tokenService.invalidate();
        mcpClientManager.evict(id);
    }

    /** 只回填「是否已配置」，密文本身由实体上的 @JsonIgnore 挡在响应之外。 */
    private GatewayInstance masked(GatewayInstance instance) {
        instance.setHasToken(StringUtils.hasText(instance.getInternalTokenCipher()));
        return instance;
    }
}
