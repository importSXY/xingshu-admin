package com.xingshu.mcp.admin.apidoc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 接口详情 → MCP 工具草稿映射（03 篇 §5.2）。YApi 原生结构与
 * {@link OpenApiDocClient} 归一化后的结构共用同一入口：
 * - name 默认 method_path 转 snake（冲突由导入侧追加序号）；
 * - path 参数 → {{ .args.x }} 插值 + argsPosition[参数]=path；
 * - req_query/req_params → inputSchema + argsPosition[参数]=query/path（平铺映射）；
 * - req_headers 有值 → requestTemplate.headers 固定头；无值 → 变量头参数；
 * - json body → 平铺一层入 inputSchema + argsToJsonBody；form → argsToFormBody；
 * - res_body 等未识别字段进 _unmapped。
 */
@Slf4j
@Component
public class ApiDocToolMapper {

    private static final Pattern PATH_PARAM = Pattern.compile("\\{(\\w+)}");

    private final ObjectMapper objectMapper = new ObjectMapper();

    public Map<String, Object> toToolDraft(JsonNode api) {
        String method = api.path("method").asText("GET").toUpperCase();
        String path = api.path("path").asText("");
        String title = api.path("title").asText("");

        Map<String, Object> draft = new LinkedHashMap<>();
        draft.put("sourceInterfaceId", api.path("_id").asLong());
        draft.put("sourceMethod", method);
        draft.put("sourcePath", path);
        draft.put("sourceTitle", title);
        draft.put("name", suggestName(method, path));
        draft.put("description", title);
        // 结构化描述：接口标题作为「做什么」预填，其余留给人工补齐
        if (title != null && !title.isBlank()) {
            Map<String, Object> descParts = new LinkedHashMap<>();
            descParts.put("audience", title);
            draft.put("descriptionParts", descParts);
        }

        Map<String, Object> properties = new LinkedHashMap<>();
        List<String> required = new ArrayList<>();
        List<String> queryArgs = new ArrayList<>();
        List<String> pathArgs = new ArrayList<>();
        List<String> headerArgs = new ArrayList<>();
        List<String> bodyArgs = new ArrayList<>();
        List<Map<String, String>> fixedHeaders = new ArrayList<>();

        // ---- 路径参数：/user/{id} → /user/{{ .args.id }} ----
        Matcher pathMatcher = PATH_PARAM.matcher(path);
        StringBuilder urlBuilder = new StringBuilder();
        Map<String, String> pathParamDesc = new LinkedHashMap<>();
        for (JsonNode p : array(api, "req_params")) {
            pathParamDesc.put(p.path("name").asText(), p.path("desc").asText(""));
        }
        while (pathMatcher.find()) {
            String param = pathMatcher.group(1);
            pathMatcher.appendReplacement(urlBuilder,
                    Matcher.quoteReplacement("{{ .args." + param + " }}"));
            if (!pathArgs.contains(param)) {
                pathArgs.add(param);
                Map<String, Object> prop = new LinkedHashMap<>();
                prop.put("type", "string");
                prop.put("description", pathParamDesc.getOrDefault(param, "路径参数"));
                properties.put(param, prop);
                required.add(param);
            }
        }
        pathMatcher.appendTail(urlBuilder);

        // ---- query 参数 ----
        for (JsonNode q : array(api, "req_query")) {
            String name = q.path("name").asText("");
            if (name.isBlank()) {
                continue;
            }
            Map<String, Object> prop = new LinkedHashMap<>();
            prop.put("type", "string");
            prop.put("description", q.path("desc").asText(""));
            properties.put(name, prop);
            if ("1".equals(q.path("required").asText())) {
                required.add(name);
            }
            queryArgs.add(name);
        }

        // ---- header：有值固定头进 requestTemplate.headers，无值变量头进 inputSchema ----
        for (JsonNode h : array(api, "req_headers")) {
            String name = h.path("name").asText("");
            String value = h.path("value").asText("");
            if (name.isBlank()) {
                continue;
            }
            if (!value.isBlank()) {
                fixedHeaders.add(Map.of("key", name, "value", value));
            } else {
                Map<String, Object> prop = new LinkedHashMap<>();
                prop.put("type", "string");
                prop.put("description", h.path("desc").asText("header 参数"));
                properties.put(name, prop);
                if ("1".equals(h.path("required").asText())) {
                    required.add(name);
                }
                headerArgs.add(name);
            }
        }

        // ---- body：json → 平铺一层 + argsToJsonBody；form → argsToFormBody ----
        String reqBodyType = api.path("req_body_type").asText("");
        boolean argsToJsonBody = false;
        boolean argsToFormBody = false;
        if ("json".equalsIgnoreCase(reqBodyType)) {
            argsToJsonBody = parseJsonBody(api.path("req_body_other").asText(""), properties, required, bodyArgs);
        } else if ("form".equalsIgnoreCase(reqBodyType)) {
            for (JsonNode f : array(api, "req_body_form")) {
                String name = f.path("name").asText("");
                if (name.isBlank()) {
                    continue;
                }
                Map<String, Object> prop = new LinkedHashMap<>();
                prop.put("type", "string");
                String desc = f.path("desc").asText("");
                if ("file".equals(f.path("type").asText())) {
                    desc = (desc + "（file 以字符串处理）").trim();
                }
                prop.put("description", desc);
                properties.put(name, prop);
                if ("1".equals(f.path("required").asText())) {
                    required.add(name);
                }
                bodyArgs.add(name);
            }
            argsToFormBody = !bodyArgs.isEmpty();
        }

        // ---- inputSchema ----
        Map<String, Object> inputSchema = new LinkedHashMap<>();
        inputSchema.put("type", "object");
        inputSchema.put("properties", properties);
        if (!required.isEmpty()) {
            inputSchema.put("required", required);
        }

        // ---- requestTemplate ----
        // 网关（spring-ai-alibaba）要求 argsPosition 为平铺映射：参数名 → 位置
        Map<String, Object> argsPosition = new LinkedHashMap<>();
        queryArgs.forEach(name -> argsPosition.put(name, "query"));
        pathArgs.forEach(name -> argsPosition.put(name, "path"));
        headerArgs.forEach(name -> argsPosition.put(name, "header"));
        bodyArgs.forEach(name -> argsPosition.put(name, "body"));

        Map<String, Object> requestTemplate = new LinkedHashMap<>();
        requestTemplate.put("method", method);
        requestTemplate.put("url", urlBuilder.toString());
        if (!fixedHeaders.isEmpty()) {
            requestTemplate.put("headers", fixedHeaders);
        }
        if (!queryArgs.isEmpty()) {
            requestTemplate.put("argsToUrlParam", true);
        }
        if (argsToJsonBody) {
            requestTemplate.put("argsToJsonBody", true);
        }
        if (argsToFormBody) {
            requestTemplate.put("argsToFormBody", true);
        }
        requestTemplate.put("argsPosition", argsPosition);

        draft.put("inputSchema", inputSchema);
        draft.put("requestTemplate", requestTemplate);

        // ---- 未识别字段原样进 _unmapped ----
        Map<String, Object> unmapped = new LinkedHashMap<>();
        unmapped.put("resBodyType", api.path("res_body_type").asText(""));
        if (api.hasNonNull("res_body")) {
            unmapped.put("resBody", api.path("res_body").asText(""));
        }
        if (api.hasNonNull("req_body_other") && !"json".equalsIgnoreCase(reqBodyType)) {
            unmapped.put("reqBodyOtherRaw", api.path("req_body_other").asText(""));
        }
        unmapped.put("catid", api.path("catid").asLong());
        draft.put("_unmapped", unmapped);
        return draft;
    }

    /** 默认工具名：method_path 转 snake，如 GET /user/info → get_user_info。 */
    public String suggestName(String method, String path) {
        String clean = toSnake(path.replaceAll("\\{\\w+}", ""));
        String base = (method.toLowerCase() + "_" + clean).replaceAll("_+", "_").replaceAll("_$", "");
        return base;
    }

    /** 草稿内重名时追加序号：name → name_2。 */
    public String dedup(String name, Set<String> used) {
        if (!used.contains(name)) {
            return name;
        }
        int i = 2;
        while (used.contains(name + "_" + i)) {
            i++;
        }
        return name + "_" + i;
    }

    private boolean parseJsonBody(String raw, Map<String, Object> properties,
                                  List<String> required, List<String> bodyArgs) {
        try {
            JsonNode schema = objectMapper.readTree(raw == null || raw.isBlank() ? "{}" : raw);
            JsonNode props = schema.path("properties");
            if (props.isObject()) {
                props.fields().forEachRemaining(e -> {
                    // 平铺一层：嵌套对象整体保留为 object 类型
                    Map<String, Object> prop = new LinkedHashMap<>();
                    prop.put("type", e.getValue().path("type").asText("string"));
                    prop.put("description", e.getValue().path("description").asText(""));
                    properties.put(e.getKey(), prop);
                    bodyArgs.add(e.getKey());
                });
            }
            if (schema.path("required").isArray()) {
                schema.path("required").forEach(r -> required.add(r.asText()));
            }
            return !bodyArgs.isEmpty();
        } catch (Exception e) {
            log.warn("req_body_other 解析失败，忽略 body 映射: {}", e.getMessage());
            return false;
        }
    }

    private Iterable<JsonNode> array(JsonNode node, String field) {
        JsonNode arr = node.path(field);
        return arr.isArray() ? arr : List.of();
    }

    private String toSnake(String s) {
        String out = s.replaceAll("([a-z0-9])([A-Z])", "$1_$2");
        out = out.replaceAll("[^a-zA-Z0-9]+", "_");
        return out.toLowerCase().replaceAll("^_+|_+$", "");
    }
}
