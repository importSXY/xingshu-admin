package com.xingshu.mcp.admin.nacos;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Nacos 3 控制台配置。
 */
@Data
@Component
@ConfigurationProperties(prefix = "xingshu.nacos")
public class NacosProperties {

    /** 控制台地址，支持逗号分隔集群，如 http://nacos1:8848,http://nacos2:8848 */
    private String consoleBaseUrl;

    /** console contextPath，Nacos 默认 /nacos（自 2.x 起未自定义部署时均为该值） */
    private String contextPath = "/nacos";

    /**
     * v3 控制台 API 地址（Nacos 3 分离部署时控制台在独立端口，如 http://host:8080）。
     * 支持逗号分隔；为空则按「主节点主机 + console-api-port」自动推导，并保留
     * 「主节点 + contextPath」作为最后回退（内置控制台的部署）。
     */
    private String consoleApiUrl;

    /** 分离部署时控制台端口（Nacos 3 默认 8080），仅在 console-api-url 未配置时用于推导。 */
    private int consoleApiPort = 8080;

    private String username;

    private String password;

    /** Nacos 是否开启鉴权；false 时跳过登录、请求不携带 Authorization（内网关闭鉴权的部署） */
    private boolean authEnabled = true;

    /** 目标命名空间 */
    private String namespace = "public";

    private int connectTimeoutMs = 3000;

    private int readTimeoutMs = 10000;

    /** 网关服务清单配置契约（dataId/group） */
    private ServiceList serviceList = new ServiceList();

    /** 网关鉴权快照配置契约（dataId/group） */
    private Authz authz = new Authz();

    /**
     * 解析集群节点地址列表：逗号分隔、去空白、补 http:// 前缀、去尾斜杠。
     */
    public List<String> serverBaseUrls() {
        return parseUrls(consoleBaseUrl);
    }

    /** 解析 v3 控制台 API 地址列表；未配置时为空（调用方回退主节点）。 */
    public List<String> consoleApiBaseUrls() {
        return parseUrls(consoleApiUrl);
    }

    /** nacos-client（gRPC）接入地址：host:port 逗号分隔，不含 contextPath。 */
    public String serverAddr() {
        List<String> addrs = new ArrayList<>();
        for (String url : serverBaseUrls()) {
            String stripped = url.replaceFirst("^https?://", "");
            int slash = stripped.indexOf('/');
            addrs.add(slash > 0 ? stripped.substring(0, slash) : stripped);
        }
        return String.join(",", addrs);
    }

    private List<String> parseUrls(String raw) {
        List<String> urls = new ArrayList<>();
        if (raw == null || raw.isBlank()) {
            return urls;
        }
        for (String part : raw.split(",")) {
            String url = part.trim();
            if (url.isEmpty()) {
                continue;
            }
            if (!url.startsWith("http://") && !url.startsWith("https://")) {
                url = "http://" + url;
            }
            while (url.endsWith("/")) {
                url = url.substring(0, url.length() - 1);
            }
            urls.add(url);
        }
        return urls;
    }

    @Data
    public static class ServiceList {
        private String dataId = "mcp-gateway-service-list.json";
        private String group = "mcp-gateway";
    }

    @Data
    public static class Authz {
        private String dataId = "mcp-gateway-authz.json";
        private String group = "mcp-gateway";
    }
}
