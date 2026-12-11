package com.xingshu.mcp.admin.service.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;
import java.util.Map;

/**
 * 服务管理 DTO。
 */
public final class ServiceModels {

    private ServiceModels() {
    }

    /** 创建/更新服务请求。 */
    @Data
    public static class ServiceUpsertRequest {
        @NotBlank(message = "服务名不能为空")
        private String name;
        /** 后端传输协议（HTTP 转 MCP）：http/https，默认 http */
        private String protocol = "http";
        /** 对外 MCP 协议（控制台「协议类型」）：mcp-sse / mcp-streamable，默认 mcp-streamable */
        private String frontProtocol;
        private String description;
        /** 初始/目标版本，默认 1.0.0 */
        private String version = "1.0.0";
        private EndpointDto endpoint;
        private BindingDto binding;
        /** 初始工具集（可选） */
        private ToolSpecDto toolSpecification;
    }

    @Data
    public static class EndpointDto {
        /** REF=引用 Nacos 命名服务；DIRECT=直连地址 */
        @NotBlank(message = "endpoint.type 不能为空")
        private String type;
        private String address;
        private Integer port;
        private String namespaceId;
        private String groupName;
        private String serviceName;
        /** 后端传输协议（控制台「传输协议」）：http/https，默认 http */
        private String transportProtocol;
        /** 后端服务暴露 MCP 的路径（remoteServerConfig.exportPath），默认 /mcp */
        private String exportPath;
        /**
         * REF 可选：随服务一并注册到 Nacos 的后端实例。
         * 命名服务不存在时由首个实例注册自动创建，无需进 Nacos 控制台。
         */
        private List<NamingInstanceDto> instances;
    }

    /** Nacos 命名服务实例（管理台手工注册，持久实例）。 */
    @Data
    public static class NamingInstanceDto {
        @NotBlank(message = "实例 IP/主机不能为空")
        private String ip;
        private Integer port;
        /** 权重，默认 1.0 */
        private Double weight;
    }

    /** 业务元数据（平台私有，入 service_bindings）。 */
    @Data
    public static class BindingDto {
        private String owner;
        private String tags;
        private String bizDesc;
        /** 网关虚拟 MCP Server 分组，空 = default（端点 /mcp） */
        private String serverGroup;
    }

    @Data
    public static class ToolSpecDto {
        private List<ToolDto> tools;
        private Map<String, ToolMetaDto> toolsMeta;
    }

    @Data
    public static class ToolDto {
        private String name;
        private String description;
        private Map<String, Object> inputSchema;
    }

    @Data
    public static class ToolMetaDto {
        private Boolean enabled;
        private Map<String, Object> templates;
    }

    /** 工具增改请求（templates 扁平为 requestTemplate）。 */
    @Data
    public static class ToolUpsertRequest {
        @NotBlank(message = "工具名不能为空")
        private String name;
        /**
         * 成品描述。仅作为向后兼容入口：descriptionParts 非空时以拼装结果为准，
         * 否则原样写入 tools[].description。
         */
        private String description;
        private Map<String, Object> inputSchema;
        private Boolean enabled = Boolean.TRUE;
        /** json-go-template 内容 */
        private Map<String, Object> requestTemplate;
        /** 结构化描述；非空时拼装后覆盖 description */
        @Valid
        private ToolDescriptionParts descriptionParts;
    }

    /**
     * 工具结构化描述片段（平台私有，不入 MCP 协议结构）。
     *
     * <p>只保留四段短文本，拼装规则见 {@code ToolDescriptionService#compose}。</p>
     */
    @Data
    public static class ToolDescriptionParts {
        /** 做什么：必填，一句话短句 */
        @Size(max = 100, message = "「做什么」不能超过 100 字")
        private String audience;
        /** 何时用 */
        @Size(max = 200, message = "「何时用」不能超过 200 字")
        private String whenToUse;
        /** 返回什么 */
        @Size(max = 200, message = "「返回什么」不能超过 200 字")
        private String returns;
        /** 前置条件 / 注意事项 */
        @Size(max = 200, message = "「注意事项」不能超过 200 字")
        private String cautions;
        /** 来源：manual/apidoc/ai。仅服务端回填（只读），作为入参时由保存逻辑按调用场景覆盖。 */
        private String source;
    }

    /** 工具启停。 */
    @Data
    public static class ToggleRequest {
        private Boolean enabled = Boolean.TRUE;
    }

    /** 发布新版本。 */
    @Data
    public static class PublishRequest {
        @NotBlank(message = "目标版本号不能为空")
        private String version;
    }

    /** 服务列表项。 */
    @Data
    public static class ServiceListItem {
        private String name;
        private String protocol;
        private String version;
        private long toolCount;
        private String description;
        /** registered（仅在册）/ online（已上线清单） */
        private String status;
        private String owner;
        private String tags;
        private String bizDesc;
        /** 网关虚拟 MCP Server 分组，空 = default */
        private String serverGroup;
        private List<String> allVersions;
    }
}
