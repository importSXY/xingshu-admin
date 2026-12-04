package com.xingshu.mcp.admin.nacos;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Nacos 地址轮询（sticky + failover）：
 * 默认固定当前节点，网络故障时切换下一节点。
 *
 * <p>两套基址：主服务节点（登录/nacos-client，含 contextPath）与 v3 控制台 API
 * （Nacos 3 分离部署时通常是控制台独立端口，contextPath 一般为 /）。</p>
 */
class NacosEndpoints {

    private final List<String> baseUrls;
    private final AtomicInteger cursor = new AtomicInteger(0);

    private NacosEndpoints(List<String> baseUrls) {
        if (baseUrls.isEmpty()) {
            throw new IllegalStateException("Nacos 地址未配置（xingshu.nacos.console-base-url / console-api-url）");
        }
        this.baseUrls = List.copyOf(baseUrls);
    }

    /** 主服务节点（xingshu.nacos.console-base-url + context-path）：用于登录与 nacos-client。 */
    static NacosEndpoints serverNodes(NacosProperties props) {
        return new NacosEndpoints(withContextPath(props.serverBaseUrls(), props.getContextPath()));
    }

    /** v3 控制台 API 基址：优先 console-api-url，未配置时回退「主节点 + contextPath」。 */
    static NacosEndpoints consoleApi(NacosProperties props) {
        List<String> urls = props.consoleApiBaseUrls();
        return new NacosEndpoints(urls.isEmpty()
                ? withContextPath(props.serverBaseUrls(), props.getContextPath())
                : urls);
    }

    String current() {
        return baseUrls.get(Math.floorMod(cursor.get(), baseUrls.size()));
    }

    /** 切换到下一节点并返回新节点。 */
    String failover() {
        return baseUrls.get(Math.floorMod(cursor.incrementAndGet(), baseUrls.size()));
    }

    int size() {
        return baseUrls.size();
    }

    /** 为每个节点追加 contextPath（空前缀时原样返回）。 */
    private static List<String> withContextPath(List<String> urls, String contextPath) {
        String suffix = contextPathSuffix(contextPath);
        if (suffix.isEmpty()) {
            return urls;
        }
        return urls.stream().map(u -> u + suffix).toList();
    }

    private static String contextPathSuffix(String rawContextPath) {
        String contextPath = rawContextPath == null ? "/" : rawContextPath.trim();
        if (contextPath.isEmpty() || "/".equals(contextPath)) {
            return "";
        }
        if (!contextPath.startsWith("/")) {
            contextPath = "/" + contextPath;
        }
        return contextPath.endsWith("/") ? contextPath.substring(0, contextPath.length() - 1) : contextPath;
    }
}
