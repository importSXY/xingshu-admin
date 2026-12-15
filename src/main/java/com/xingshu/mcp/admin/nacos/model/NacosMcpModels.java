package com.xingshu.mcp.admin.nacos.model;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Nacos MCP Registry 模型（官方控制台 API /v3/console/ai/mcp）。
 * 未识别字段一律忽略（ignoreUnknown），保持对 Nacos 版本演进的兼容。
 */
public final class NacosMcpModels {

    private NacosMcpModels() {
    }

    /** 版本信息：发布机制通过 version + is_latest 表达。 */
    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class VersionDetail {
        private String version;
        @JsonProperty("release_date")
        @JsonAlias("releaseDate")
        private String releaseDate;
        @JsonProperty("is_latest")
        @JsonAlias("latest")
        private Boolean isLatest;
    }

    /** 服务声明。 */
    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class ServerSpecification {
        /** 更新时必填（系统生成 UUID） */
        private String id;
        private String name;
        /** 后端协议：HTTP 转 MCP 场景为 http/https（传输协议） */
        private String protocol;
        /** 对外 MCP 协议：mcp-sse / mcp-streamable（对应控制台「协议类型」） */
        private String frontProtocol;
        private String description;
        private VersionDetail versionDetail;
        private Boolean enabled;
        private String namespaceId;
        /** 远程服务配置（非 stdio 协议时携带，对齐控制台） */
        private RemoteServerConfig remoteServerConfig;
    }

    /** 远程服务配置（对齐 Nacos McpServerRemoteServiceConfig）。 */
    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class RemoteServerConfig {
        /** 后端服务暴露 MCP 的路径，控制台默认 /mcp */
        private String exportPath;
        /** REF 端点指向的命名服务（对齐 Nacos McpServiceRef） */
        private ServiceRef serviceRef;

        /** 对应 Nacos McpServiceRef。 */
        @Data
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @JsonIgnoreProperties(ignoreUnknown = true)
        public static class ServiceRef {
            private String namespaceId;
            private String groupName;
            private String serviceName;
            /** 后端传输协议（http/https）：详情 backendEndpoints[].protocol 的来源，缺省时需回填 */
            private String transportProtocol;
        }
    }

    /** 工具定义（name/description/inputSchema）。 */
    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Tool {
        private String name;
        private String description;
        private Map<String, Object> inputSchema;
    }

    /** 工具元数据：启停 + 协议转化模版（templates["json-go-template"]）。 */
    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class ToolMeta {
        private Boolean enabled;
        private Map<String, Object> templates;
    }

    /** 工具集。 */
    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class ToolSpecification {
        private List<Tool> tools;
        private Map<String, ToolMeta> toolsMeta;
    }

    /**
     * 端点：与 Nacos 官方 McpEndpointSpec 一致（type + data）。
     * REF 时 data 必含 namespaceId/groupName/serviceName；DIRECT 时必含 address/port；
     * transportProtocol（http/https）为控制台附加的后端传输协议。
     */
    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class EndpointSpecification {
        /** REF=引用 Nacos 命名服务；DIRECT=直连地址 */
        private String type;
        private Map<String, String> data;
    }

    /** GET / 详情响应。 */
    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class McpServerDetail {
        private String id;
        private String name;
        private String protocol;
        private String frontProtocol;
        private String description;
        private String namespaceId;
        private VersionDetail versionDetail;
        private RemoteServerConfig remoteServerConfig;
        @JsonAlias("toolSpecification")
        private ToolSpecification toolSpec;
        @JsonAlias("endpointSpecification")
        private EndpointSpecification endpointSpec;
        private List<String> allVersions;
        /** 带发布信息的完整版本列表（Nacos allVersions 原始结构，序列化为 camelCase）。 */
        private List<VersionDetail> allVersionDetails;
        private Long toolCount;

        /**
         * allVersions 兼容处理：Nacos 返回对象数组（含 version/release_date/is_latest），
         * 早期格式则是字符串数组，统一规整出版本号列表与完整版本明细。
         */
        @JsonProperty("allVersions")
        public void setAllVersions(List<Object> raw) {
            if (raw == null) {
                this.allVersions = null;
                this.allVersionDetails = null;
                return;
            }
            List<String> versions = new ArrayList<>(raw.size());
            List<VersionDetail> details = new ArrayList<>(raw.size());
            for (Object item : raw) {
                VersionDetail detail = toVersionDetail(item);
                if (detail == null || detail.getVersion() == null) {
                    continue;
                }
                versions.add(detail.getVersion());
                details.add(detail);
            }
            this.allVersions = versions;
            this.allVersionDetails = details;
        }

        private static VersionDetail toVersionDetail(Object item) {
            if (item == null) {
                return null;
            }
            VersionDetail detail = new VersionDetail();
            if (item instanceof Map<?, ?> map) {
                detail.setVersion(toText(firstNonNull(map.get("version"), map.get("name"))));
                detail.setReleaseDate(toText(firstNonNull(map.get("release_date"), map.get("releaseDate"))));
                Object latest = firstNonNull(map.get("is_latest"), map.get("latest"));
                detail.setIsLatest(latest == null ? null : Boolean.valueOf(String.valueOf(latest)));
            } else {
                detail.setVersion(String.valueOf(item));
            }
            return detail;
        }

        private static Object firstNonNull(Object a, Object b) {
            return a != null ? a : b;
        }

        private static String toText(Object value) {
            return value == null ? null : String.valueOf(value);
        }
    }

    /** GET /list 分页响应。 */
    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class McpListResult {
        private long totalCount;
        private int pageNo;
        private int pageSize;
        @JsonAlias({"pageItems", "data", "mcpServerInfoList", "list"})
        private List<McpServerDetail> items;
    }
}
