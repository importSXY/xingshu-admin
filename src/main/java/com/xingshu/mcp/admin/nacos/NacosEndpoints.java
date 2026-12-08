package com.xingshu.mcp.admin.nacos;

import lombok.extern.slf4j.Slf4j;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Nacos 地址轮询（sticky + failover）：
 * 默认固定当前节点，网络故障时切换下一节点。
 *
 * <p>两套基址：主服务节点（登录/nacos-client，含 contextPath）与 v3 控制台 API
 * （Nacos 3 分离部署时是控制台独立端口，contextPath 一般为 /）。</p>
 */
@Slf4j
class NacosEndpoints {

    private final List<String> baseUrls;
    private final AtomicInteger cursor = new AtomicInteger(0);

    private NacosEndpoints(List<String> baseUrls) {
        if (baseUrls.isEmpty()) {
            throw new IllegalStateException("Nacos 地址未配置（xingshu.nacos.console-base-url / console-api-url）");
        }
        this.baseUrls = List.copyOf(baseUrls);
    }

    /** 主服务节点（xingshu.nacos.console-base-url + context-path）：用于 nacos-client。 */
    static NacosEndpoints serverNodes(NacosProperties props) {
        return new NacosEndpoints(withContextPath(props.serverBaseUrls(), props.getContextPath()));
    }

    /**
     * 登录基址：主服务（含 contextPath）优先，其次控制台端口（无 contextPath）。
     * Nacos 3 分离部署时登录接口由主服务提供；控制台端口的登录接口作为回退，
     * 避免不同 3.x 小版本把 /v3/auth/* 只挂在控制台进程上的差异。
     */
    static NacosEndpoints authTargets(NacosProperties props) {
        LinkedHashSet<String> targets = new LinkedHashSet<>(
                withContextPath(props.serverBaseUrls(), props.getContextPath()));
        targets.addAll(deriveConsoleBaseUrls(props.serverBaseUrls(), props.getConsoleApiPort()));
        return new NacosEndpoints(new ArrayList<>(targets));
    }

    /**
     * v3 控制台 API 基址：优先 console-api-url；未配置时按分离部署推导
     * 「主机 + consoleApiPort（默认 8080）、无 contextPath」，并把
     * 「主节点 + contextPath」追加为最后回退，兼容内置控制台的部署。
     */
    static NacosEndpoints consoleApi(NacosProperties props) {
        List<String> configured = props.consoleApiBaseUrls();
        if (!configured.isEmpty()) {
            return new NacosEndpoints(configured);
        }
        LinkedHashSet<String> candidates = new LinkedHashSet<>(
                deriveConsoleBaseUrls(props.serverBaseUrls(), props.getConsoleApiPort()));
        candidates.addAll(withContextPath(props.serverBaseUrls(), props.getContextPath()));
        return new NacosEndpoints(new ArrayList<>(candidates));
    }

    /** 分离部署：把主服务节点的主机换成控制台端口，并去掉 contextPath。 */
    private static List<String> deriveConsoleBaseUrls(List<String> serverUrls, int consolePort) {
        List<String> urls = new ArrayList<>();
        for (String serverUrl : serverUrls) {
            try {
                URI uri = URI.create(serverUrl);
                if (uri.getHost() == null) {
                    continue;
                }
                String scheme = uri.getScheme() == null ? "http" : uri.getScheme();
                urls.add(new URI(scheme, null, uri.getHost(), consolePort, null, null, null).toString());
            } catch (Exception e) {
                log.warn("Nacos 地址解析失败，跳过控制台基址推导: {}", serverUrl);
            }
        }
        return urls;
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
