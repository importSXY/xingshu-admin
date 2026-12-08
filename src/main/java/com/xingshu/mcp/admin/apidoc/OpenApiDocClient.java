package com.xingshu.mcp.admin.apidoc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.CryptoUtils;
import com.xingshu.mcp.admin.common.ErrorCode;
import com.xingshu.mcp.admin.spi.ApiDocSource;
import com.xingshu.mcp.admin.apidoc.entity.ApiDocSourceConfig;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * OpenAPI / Swagger 文档接入：把 3.x 与 2.0 规范解析成与 YApi 一致的最小结构，
 * 复用同一套草稿映射与导入管线。
 *
 * <p>覆盖范围：Swagger 2.0、OpenAPI 3.0/3.1（springdoc、Knife4j、Apifox / Postman 导出的
 * OpenAPI 均适用）。文档地址支持 JSON 与 YAML；鉴权可配请求头名称 + 值。</p>
 *
 * <p>接口 id 用文档内的遍历序号（1 起），同一份文档稳定；分组取 operation 的第一个 tag，
 * 没有 tag 的归入「默认分组」。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OpenApiDocClient implements ApiDocSource {

    private static final String[] HTTP_METHODS =
            {"get", "post", "put", "delete", "patch", "head", "options", "trace"};
    private static final int MAX_DEREF_DEPTH = 8;
    private static final long CACHE_TTL_MS = 120_000L;

    private final CryptoUtils cryptoUtils;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final Map<String, RestClient> clients = new ConcurrentHashMap<>();
    private final Map<String, CachedDoc> cache = new ConcurrentHashMap<>();

    @Override
    public String id() {
        return "openapi";
    }

    @Override
    public String sourceType() {
        return ApiDocSourceConfig.TYPE_OPENAPI;
    }

    @Override
    public String verify(ApiDocSourceConfig source, String credentialPlain) {
        JsonNode root = fetchSpec(source.getSpecUrl(), source.getAuthHeader(), credentialPlain);
        if (root == null || !root.path("paths").isObject() || root.path("paths").isEmpty()) {
            throw new BizException(ErrorCode.API_DOC_SOURCE_UNAVAILABLE,
                    "文档中没有可用接口（paths 为空），请确认地址指向 OpenAPI JSON/YAML");
        }
        String title = root.path("info").path("title").asText("");
        return title.isBlank() ? "OpenAPI 文档" : title;
    }

    @Override
    public JsonNode getSourceMeta(ApiDocSourceConfig source) {
        JsonNode root = doc(source).root;
        ObjectNode info = objectMapper.createObjectNode();
        info.put("_id", 0);
        info.put("name", root.path("info").path("title").asText(""));
        info.put("version", root.path("info").path("version").asText(""));
        info.put("specUrl", source.getSpecUrl());
        info.put("sourceType", ApiDocSourceConfig.TYPE_OPENAPI);
        return info;
    }

    @Override
    public JsonNode getCatMenu(ApiDocSourceConfig source) {
        ArrayNode menu = objectMapper.createArrayNode();
        for (Map.Entry<String, Long> e : doc(source).tagIds.entrySet()) {
            ObjectNode node = menu.addObject();
            node.put("_id", e.getValue());
            node.put("name", e.getKey());
            node.putArray("list");
        }
        return menu;
    }

    @Override
    public List<JsonNode> listAllInterfaces(ApiDocSourceConfig source) {
        return doc(source).summaries;
    }

    @Override
    public List<JsonNode> listAllCatInterfaces(ApiDocSourceConfig source, long catId) {
        List<JsonNode> rows = new ArrayList<>();
        for (JsonNode s : doc(source).summaries) {
            if (s.path("catid").asLong() == catId) {
                rows.add(s);
            }
        }
        return rows;
    }

    @Override
    public JsonNode getInterface(ApiDocSourceConfig source, long interfaceId) {
        JsonNode detail = doc(source).details.get(interfaceId);
        if (detail == null) {
            throw new BizException(ErrorCode.API_DOC_SOURCE_UNAVAILABLE,
                    "接口不存在或文档已变更: " + interfaceId + "，请返回上一步重新勾选");
        }
        return detail;
    }

    // ------------------------------------------------------------------
    // 文档拉取与解析
    // ------------------------------------------------------------------

    /** 带缓存的文档（缓存键含地址与鉴权，凭证变更自然失效）。 */
    private Doc doc(ApiDocSourceConfig source) {
        String key = source.getSpecUrl() + '|' + source.getAuthHeader() + '|'
                + Integer.toHexString(String.valueOf(source.getTokenCipher()).hashCode());
        CachedDoc cached = cache.get(key);
        long now = System.currentTimeMillis();
        if (cached != null && now - cached.loadedAt < CACHE_TTL_MS) {
            return cached.doc;
        }
        JsonNode root = fetchSpec(source.getSpecUrl(), source.getAuthHeader(), credential(source));
        Doc doc = buildDoc(root);
        cache.put(key, new CachedDoc(doc, now));
        return doc;
    }

    private JsonNode fetchSpec(String specUrl, String authHeader, String credential) {
        if (specUrl == null || specUrl.isBlank()) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "OpenAPI 文档地址不能为空");
        }
        String raw;
        try {
            raw = clientOf(specUrl).get().uri(specUrl)
                    .headers(h -> applyAuth(h, authHeader, credential))
                    .retrieve().body(String.class);
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(ErrorCode.API_DOC_SOURCE_UNAVAILABLE,
                    "拉取 OpenAPI 文档失败: " + e.getMessage());
        }
        return parseSpec(raw, specUrl);
    }

    private void applyAuth(org.springframework.http.HttpHeaders headers, String authHeader, String credential) {
        if (credential == null || credential.isBlank()) {
            return;
        }
        String name = (authHeader == null || authHeader.isBlank()) ? "Authorization" : authHeader.trim();
        headers.set(name, credential);
    }

    /** JSON 与 YAML 自适应：以 { 开头按 JSON 解析，否则按 YAML（SafeConstructor 禁自定义标签）。 */
    private JsonNode parseSpec(String raw, String specUrl) {
        if (raw == null || raw.isBlank()) {
            throw new BizException(ErrorCode.API_DOC_SOURCE_UNAVAILABLE, "OpenAPI 文档内容为空: " + specUrl);
        }
        String text = raw.trim();
        try {
            if (text.startsWith("{")) {
                return objectMapper.readTree(text);
            }
            Object loaded = new Yaml(new SafeConstructor(new LoaderOptions())).load(text);
            return objectMapper.valueToTree(loaded);
        } catch (Exception e) {
            throw new BizException(ErrorCode.API_DOC_SOURCE_UNAVAILABLE,
                    "OpenAPI 文档解析失败（仅支持 JSON / YAML）: " + e.getMessage());
        }
    }

    private RestClient clientOf(String specUrl) {
        String origin = originOf(specUrl);
        return clients.computeIfAbsent(origin, key -> {
            HttpClient httpClient = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(5))
                    .followRedirects(HttpClient.Redirect.NORMAL)
                    .build();
            JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
            factory.setReadTimeout(Duration.ofSeconds(20));
            return RestClient.builder().requestFactory(factory).build();
        });
    }

    private static String originOf(String url) {
        int idx = url.indexOf("://");
        if (idx < 0) {
            return url;
        }
        int slash = url.indexOf('/', idx + 3);
        return slash < 0 ? url : url.substring(0, slash);
    }

    private String credential(ApiDocSourceConfig source) {
        String cipher = source.getTokenCipher();
        return (cipher == null || cipher.isBlank()) ? "" : cryptoUtils.decrypt(cipher);
    }

    // ------------------------------------------------------------------
    // 规范 → YApi 风格结构
    // ------------------------------------------------------------------

    private Doc buildDoc(JsonNode root) {
        boolean v3 = root.path("openapi").asText("").startsWith("3");
        Doc doc = new Doc(root);
        JsonNode paths = root.path("paths");
        long seq = 0;
        for (Map.Entry<String, JsonNode> pathEntry : iterable(paths)) {
            String path = pathEntry.getKey();
            JsonNode pathItem = pathEntry.getValue();
            for (String method : HTTP_METHODS) {
                JsonNode op = pathItem.path(method);
                if (op.isMissingNode() || !op.isObject()) {
                    continue;
                }
                seq++;
                String tag = firstTag(op);
                long catId = doc.tagIds.computeIfAbsent(tag, k -> (long) (doc.tagIds.size() + 1));
                JsonNode detail = buildOperation(root, v3, seq, path, method.toUpperCase(), tag, catId, op, pathItem);
                doc.details.put(seq, detail);

                ObjectNode summary = objectMapper.createObjectNode();
                summary.put("_id", seq);
                summary.put("title", detail.path("title").asText(""));
                summary.put("method", method.toUpperCase());
                summary.put("path", path);
                summary.put("catid", catId);
                summary.put("tag", tag);
                doc.summaries.add(summary);
            }
        }
        return doc;
    }

    private JsonNode buildOperation(JsonNode root, boolean v3, long id, String path, String method,
                                    String tag, long catId, JsonNode op, JsonNode pathItem) {
        ObjectNode detail = objectMapper.createObjectNode();
        detail.put("_id", id);
        detail.put("title", titleOf(op, method, path));
        detail.put("method", method);
        detail.put("path", path);
        detail.put("catid", catId);
        detail.put("tag", tag);
        detail.put("description", op.path("description").asText(""));

        ArrayNode reqParams = detail.putArray("req_params");
        ArrayNode reqQuery = detail.putArray("req_query");
        ArrayNode reqHeaders = detail.putArray("req_headers");

        // 参数：pathItem 级与 operation 级合并（operation 覆盖同名）
        Map<String, JsonNode> params = new LinkedHashMap<>();
        collectParams(params, root, pathItem.path("parameters"));
        collectParams(params, root, op.path("parameters"));
        JsonNode bodySchema = null;

        for (JsonNode p : params.values()) {
            String in = p.path("in").asText("");
            String name = p.path("name").asText("");
            if (name.isBlank()) {
                continue;
            }
            boolean required = p.path("required").asBoolean(false);
            String desc = textOf(p, "description", "summary");
            switch (in) {
                case "path" -> reqParams.add(paramNode(name, desc, true));
                case "query" -> reqQuery.add(paramNode(name, desc, required));
                case "header" -> reqHeaders.add(paramNode(name, desc, required));
                case "body" -> bodySchema = p.path("schema");
                default -> {
                    // cookie / formData 等暂不映射
                }
            }
        }

        // 请求体：3.x 走 requestBody.content，2.0 走 parameters[in=body] 或 formData
        if (v3) {
            JsonNode content = op.path("requestBody").path("content");
            if (content.isObject() && !content.isEmpty()) {
                JsonNode media = content.has("application/json") ? content.get("application/json")
                        : content.elements().next();
                if (media != null && media.has("schema")) {
                    bodySchema = media.get("schema");
                }
            }
        }
        if (bodySchema != null && !bodySchema.isMissingNode()) {
            JsonNode normalized = normalizeSchema(bodySchema, root, v3, 0);
            detail.put("req_body_type", "json");
            detail.put("req_body_other", toJsonString(normalized));
        }

        // 响应：优先 200/201，否则第一个 2xx
        JsonNode respSchema = responseSchema(op, root, v3);
        detail.put("res_body_type", "json");
        if (respSchema != null) {
            detail.put("res_body", toJsonString(normalizeSchema(respSchema, root, v3, 0)));
        }
        return detail;
    }

    private ObjectNode paramNode(String name, String desc, boolean required) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("name", name);
        node.put("desc", desc);
        node.put("required", required ? "1" : "0");
        return node;
    }

    private void collectParams(Map<String, JsonNode> into, JsonNode root, JsonNode array) {
        if (array == null || !array.isArray()) {
            return;
        }
        for (JsonNode p : array) {
            JsonNode resolved = deref(p, root, 0);
            String name = resolved.path("name").asText("");
            if (!name.isBlank()) {
                into.put(name + '|' + resolved.path("in").asText(""), resolved);
            }
        }
    }

    private JsonNode responseSchema(JsonNode op, JsonNode root, boolean v3) {
        JsonNode responses = op.path("responses");
        if (!responses.isObject()) {
            return null;
        }
        JsonNode picked = responses.has("200") ? responses.get("200")
                : responses.has("201") ? responses.get("201") : null;
        if (picked == null) {
            for (Map.Entry<String, JsonNode> e : iterable(responses)) {
                if (e.getKey().startsWith("2")) {
                    picked = e.getValue();
                    break;
                }
            }
        }
        if (picked == null) {
            return null;
        }
        JsonNode resolved = deref(picked, root, 0);
        if (v3) {
            JsonNode content = resolved.path("content");
            if (content.isObject() && !content.isEmpty()) {
                JsonNode media = content.has("application/json") ? content.get("application/json")
                        : content.elements().next();
                return media.path("schema");
            }
            return null;
        }
        return resolved.has("schema") ? resolved.get("schema") : null;
    }

    /**
     * schema 精简：解 $ref、合并 allOf、裁剪到 MCP 工具需要的子集
     * （type / properties / required / items / description / enum）。
     */
    private JsonNode normalizeSchema(JsonNode schema, JsonNode root, boolean v3, int depth) {
        if (schema == null || schema.isMissingNode() || depth > MAX_DEREF_DEPTH) {
            return objectMapper.createObjectNode();
        }
        JsonNode node = deref(schema, root, depth);
        ObjectNode out = objectMapper.createObjectNode();

        // allOf 合并为单一对象
        if (node.path("allOf").isArray()) {
            ObjectNode mergedProps = objectMapper.createObjectNode();
            ArrayNode mergedRequired = objectMapper.createArrayNode();
            for (JsonNode part : node.get("allOf")) {
                JsonNode n = normalizeSchema(part, root, v3, depth + 1);
                if (n.path("properties").isObject()) {
                    n.get("properties").fields().forEachRemaining(e -> mergedProps.set(e.getKey(), e.getValue()));
                }
                if (n.path("required").isArray()) {
                    n.get("required").forEach(r -> mergedRequired.add(r.asText()));
                }
            }
            out.put("type", "object");
            out.set("properties", mergedProps);
            if (!mergedRequired.isEmpty()) {
                out.set("required", mergedRequired);
            }
            return out;
        }

        out.put("type", node.path("type").asText("object"));
        String desc = textOf(node, "description", "title");
        if (!desc.isBlank()) {
            out.put("description", desc);
        }
        if (node.path("enum").isArray()) {
            out.set("enum", node.get("enum"));
        }
        if (node.path("properties").isObject()) {
            ObjectNode props = objectMapper.createObjectNode();
            node.get("properties").fields().forEachRemaining(e ->
                    props.set(e.getKey(), normalizeSchema(e.getValue(), root, v3, depth + 1)));
            out.set("properties", props);
        }
        if (node.path("required").isArray()) {
            ArrayNode req = objectMapper.createArrayNode();
            node.get("required").forEach(r -> req.add(r.asText()));
            out.set("required", req);
        }
        if ("array".equals(out.path("type").asText()) && node.has("items")) {
            out.set("items", normalizeSchema(node.get("items"), root, v3, depth + 1));
        }
        return out;
    }

    /** 解析本地 $ref（#/components/schemas/X 或 #/definitions/X）。 */
    private JsonNode deref(JsonNode node, JsonNode root, int depth) {
        if (node == null || depth > MAX_DEREF_DEPTH || !node.isObject()) {
            return node;
        }
        JsonNode refNode = node.get("$ref");
        if (refNode == null || !refNode.isTextual()) {
            return node;
        }
        String ref = refNode.asText();
        if (!ref.startsWith("#/")) {
            return node;
        }
        JsonNode target = root;
        for (String token : ref.substring(2).split("/")) {
            target = target.path(token.replace("~1", "/").replace("~0", "~"));
        }
        return target.isMissingNode() ? node : deref(target, root, depth + 1);
    }

    private String titleOf(JsonNode op, String method, String path) {
        String title = op.path("summary").asText("");
        if (title.isBlank()) {
            title = op.path("operationId").asText("");
        }
        return title.isBlank() ? method + " " + path : title;
    }

    private String firstTag(JsonNode op) {
        JsonNode tags = op.path("tags");
        if (tags.isArray() && !tags.isEmpty()) {
            String t = tags.get(0).asText("");
            if (!t.isBlank()) {
                return t;
            }
        }
        return "默认分组";
    }

    private String textOf(JsonNode node, String... fields) {
        for (String f : fields) {
            String v = node.path(f).asText("");
            if (!v.isBlank()) {
                return v;
            }
        }
        return "";
    }

    private String toJsonString(JsonNode node) {
        try {
            return objectMapper.writeValueAsString(node);
        } catch (Exception e) {
            return "{}";
        }
    }

    private static Iterable<Map.Entry<String, JsonNode>> iterable(JsonNode node) {
        return node.isObject() ? node::fields : List.<Map.Entry<String, JsonNode>>of();
    }

    // ------------------------------------------------------------------

    /** 解析后的文档：根节点、分组、全量详情、列表摘要。 */
    private static final class Doc {
        private final JsonNode root;
        private final Map<String, Long> tagIds = new LinkedHashMap<>();
        private final Map<Long, JsonNode> details = new LinkedHashMap<>();
        private final List<JsonNode> summaries = new ArrayList<>();

        private Doc(JsonNode root) {
            this.root = root;
        }
    }

    private record CachedDoc(Doc doc, long loadedAt) {
    }
}
