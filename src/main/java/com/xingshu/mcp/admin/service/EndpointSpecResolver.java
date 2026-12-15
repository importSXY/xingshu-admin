package com.xingshu.mcp.admin.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.ErrorCode;
import com.xingshu.mcp.admin.nacos.NacosProperties;
import com.xingshu.mcp.admin.nacos.model.NacosMcpModels.EndpointSpecification;
import com.xingshu.mcp.admin.nacos.model.NacosMcpModels.McpServerDetail;
import com.xingshu.mcp.admin.nacos.model.NacosMcpModels.RemoteServerConfig;
import com.xingshu.mcp.admin.service.entity.ServiceBinding;
import com.xingshu.mcp.admin.service.mapper.ServiceBindingMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 重建已存在服务的 endpointSpecification。
 * Nacos 详情接口（GET /v3/console/ai/mcp）不返回 endpointSpecification，
 * 而更新接口对非 stdio 服务强制要求该参数，缺失时返回 400
 * 「endpointSpecification is required if mcp server type not local」。
 * 重建来源（按优先级）：详情自带 endpointSpec → remoteServerConfig.serviceRef → service_bindings 表。
 */
@Component
@RequiredArgsConstructor
public class EndpointSpecResolver {

    private final ServiceBindingMapper bindingMapper;
    private final NacosProperties nacosProperties;

    /** 能重建则返回 REF 端点声明；无法重建（如 DIRECT 端点且无本地绑定记录）返回 null。 */
    public EndpointSpecification resolve(McpServerDetail detail) {
        if (detail == null) {
            return null;
        }
        if (detail.getEndpointSpec() != null) {
            return detail.getEndpointSpec();
        }
        String transportProtocol = transportProtocolOf(detail);
        RemoteServerConfig remote = detail.getRemoteServerConfig();
        if (remote != null && remote.getServiceRef() != null
                && StringUtils.hasText(remote.getServiceRef().getServiceName())) {
            String current = remote.getServiceRef().getTransportProtocol();
            return ref(remote.getServiceRef().getNamespaceId(),
                    remote.getServiceRef().getGroupName(),
                    remote.getServiceRef().getServiceName(),
                    StringUtils.hasText(current) ? current : transportProtocol);
        }
        ServiceBinding binding = bindingMapper.selectOne(Wrappers.<ServiceBinding>lambdaQuery()
                .eq(ServiceBinding::getMcpServiceName, detail.getName()));
        if (binding != null && StringUtils.hasText(binding.getBackendServiceRef())) {
            return ref(binding.getNamespace(), binding.getGroupName(), binding.getBackendServiceRef(),
                    transportProtocol);
        }
        return null;
    }

    /**
     * 后端传输协议：优先服务详情顶层 protocol（http/https），缺省或非传输协议时回退 http。
     * 必须随 REF 端点声明一起回传，否则 Nacos 会用 endpointSpecification 覆盖 serviceRef 并置空
     * transportProtocol，详情接口的 backendEndpoints[].protocol 随之变成 null。
     */
    private String transportProtocolOf(McpServerDetail detail) {
        String protocol = detail.getProtocol();
        if (StringUtils.hasText(protocol)) {
            String p = protocol.trim().toLowerCase();
            if ("http".equals(p) || "https".equals(p)) {
                return p;
            }
        }
        return "http";
    }

    /** 更新已存在服务时使用：非 stdio 服务必须能重建端点声明，否则 Nacos 会拒绝（400）。 */
    public EndpointSpecification requireForUpdate(McpServerDetail detail) {
        EndpointSpecification spec = resolve(detail);
        if (spec == null && detail != null && !"stdio".equalsIgnoreCase(detail.getProtocol())) {
            throw new BizException(ErrorCode.VALIDATION_ERROR,
                    "无法重建服务 " + detail.getName() + " 的后端端点配置"
                            + "（Nacos 详情接口不返回 endpointSpecification，且未找到 REF 引用或本地绑定），"
                            + "请先在「服务管理」中重新保存一次该服务的端点配置");
        }
        return spec;
    }

    private EndpointSpecification ref(String namespaceId, String groupName, String serviceName,
                                      String transportProtocol) {
        EndpointSpecification spec = new EndpointSpecification();
        spec.setType("REF");
        Map<String, String> data = new LinkedHashMap<>();
        data.put("namespaceId", StringUtils.hasText(namespaceId) ? namespaceId.trim() : defaultNamespace());
        data.put("groupName", StringUtils.hasText(groupName) ? groupName.trim() : "DEFAULT_GROUP");
        data.put("serviceName", serviceName.trim());
        data.put("transportProtocol", transportProtocol);
        spec.setData(data);
        return spec;
    }

    private String defaultNamespace() {
        return StringUtils.hasText(nacosProperties.getNamespace()) ? nacosProperties.getNamespace() : "public";
    }
}
