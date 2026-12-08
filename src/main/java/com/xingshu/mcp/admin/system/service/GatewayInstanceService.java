package com.xingshu.mcp.admin.system.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.xingshu.mcp.admin.audit.Audited;
import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.ErrorCode;
import com.xingshu.mcp.admin.system.entity.GatewayInstance;
import com.xingshu.mcp.admin.system.mapper.GatewayInstanceMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 网关实例管理（监控轮询与在线调试目标）。
 */
@Service
@RequiredArgsConstructor
public class GatewayInstanceService {

    private final GatewayInstanceMapper instanceMapper;

    public List<GatewayInstance> listAll() {
        return instanceMapper.selectList(Wrappers.<GatewayInstance>lambdaQuery()
                .orderByAsc(GatewayInstance::getId));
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
    public GatewayInstance create(GatewayInstance instance) {
        instance.setId(null);
        instanceMapper.insert(instance);
        return instance;
    }

    @Audited(action = "instance.update", targetType = "instance", targetId = "#id")
    public GatewayInstance update(Long id, GatewayInstance instance) {
        require(id);
        instance.setId(id);
        instanceMapper.updateById(instance);
        return instance;
    }

    @Audited(action = "instance.delete", targetType = "instance", targetId = "#id")
    public void delete(Long id) {
        require(id);
        instanceMapper.deleteById(id);
    }
}
