package com.xingshu.mcp.admin.apidoc;

import com.fasterxml.jackson.databind.JsonNode;
import com.xingshu.mcp.admin.spi.ApiDocSource;
import com.xingshu.mcp.admin.apidoc.entity.ApiDocSourceConfig;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 接口浏览装配：把来源实现（YApi / OpenAPI）的原始响应转换为前端契约结构。
 * 分组树（含子分组与接口数量）+ 全量接口列表（_id→id、catid→catId 字段映射）。
 */
@Service
@RequiredArgsConstructor
public class ApiDocBrowseService {

    private final ApiDocSourceRegistry registry;
    private final ApiDocSourceService sourceService;
    private final ApiDocToolMapper toolMapper;

    /**
     * 分组树：{@code [{id, name, count, children?}]}。
     * count 为父级直接接口数 + 全部子孙分组接口数；兼容两种菜单结构：
     * ① getCatMenu 自带 list 嵌套子分组；② 平铺返回，以 parent_id（<=0 为一级）关联。
     */
    public List<Map<String, Object>> catTree(Long sourceId) {
        ApiDocSourceConfig source = sourceService.require(sourceId);
        ApiDocSource apiDocSource = registry.resolve(source.getSourceType());
        JsonNode menu = apiDocSource.getCatMenu(source);
        Map<Long, Integer> directCounts = new HashMap<>();
        for (JsonNode it : apiDocSource.listAllInterfaces(source)) {
            directCounts.merge(catIdOf(it), 1, Integer::sum);
        }

        List<JsonNode> nodes = new ArrayList<>();
        if (menu != null && menu.isArray()) {
            menu.forEach(nodes::add);
        }
        if (nodes.stream().anyMatch(n -> n.has("list"))) {
            List<Map<String, Object>> tree = new ArrayList<>();
            for (JsonNode n : nodes) {
                tree.add(toCatNode(n, directCounts));
            }
            return tree;
        }
        return buildTreeFromFlat(nodes, directCounts);
    }

    /**
     * 全量接口列表：{@code [{id, title, method, path, catId, suggestedToolName}]}（已自动翻页取全）。
     * suggestedToolName 与草稿生成的默认工具名同源（{@link ApiDocToolMapper#suggestName}），保证勾选页预览即所得。
     */
    public List<Map<String, Object>> interfaces(Long sourceId, Long catId) {
        ApiDocSourceConfig source = sourceService.require(sourceId);
        ApiDocSource apiDocSource = registry.resolve(source.getSourceType());
        List<JsonNode> raw = (catId == null)
                ? apiDocSource.listAllInterfaces(source)
                : apiDocSource.listAllCatInterfaces(source, catId);
        List<Map<String, Object>> rows = new ArrayList<>(raw.size());
        for (JsonNode it : raw) {
            String method = it.path("method").asText("GET").toUpperCase();
            String path = it.path("path").asText("");
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", sourceIdOf(it));
            row.put("title", it.path("title").asText(""));
            row.put("method", method);
            row.put("path", path);
            row.put("suggestedToolName", toolMapper.suggestName(method, path));
            row.put("catId", catIdOf(it));
            rows.add(row);
        }
        return rows;
    }

    // ------------------------------------------------------------------

    /** 来源侧接口主键兼容：YApi(Mongo) 返回 _id，OpenAPI 适配层与部分视图用 id。 */
    private static long sourceIdOf(JsonNode node) {
        if (node.hasNonNull("_id")) {
            return node.get("_id").asLong();
        }
        return node.path("id").asLong();
    }

    /** 接口所属分组字段兼容：原生为 catid，部分版本用 cat_id / catId。 */
    private static long catIdOf(JsonNode node) {
        for (String field : new String[]{"catid", "cat_id", "catId"}) {
            if (node.hasNonNull(field)) {
                return node.get(field).asLong();
            }
        }
        return 0L;
    }

    // ------------------------------------------------------------------

    /** 结构①：getCatMenu 返回的节点自带 list 子分组。 */
    private Map<String, Object> toCatNode(JsonNode cat, Map<Long, Integer> directCounts) {
        long id = sourceIdOf(cat);
        List<Map<String, Object>> children = new ArrayList<>();
        int count = directCounts.getOrDefault(id, 0);
        for (JsonNode sub : cat.path("list")) {
            Map<String, Object> child = toCatNode(sub, directCounts);
            count += (Integer) child.get("count");
            children.add(child);
        }
        return catNode(id, cat.path("name").asText(""), count, children);
    }

    /** 结构②：平铺节点按 parent_id 组装（parent_id<=0 视为一级分组）。 */
    private List<Map<String, Object>> buildTreeFromFlat(List<JsonNode> nodes, Map<Long, Integer> directCounts) {
        Map<Long, List<JsonNode>> childrenByParent = new HashMap<>();
        List<JsonNode> roots = new ArrayList<>();
        for (JsonNode n : nodes) {
            long parentId = n.path("parent_id").asLong(-1);
            if (parentId <= 0) {
                roots.add(n);
            } else {
                childrenByParent.computeIfAbsent(parentId, k -> new ArrayList<>()).add(n);
            }
        }
        List<Map<String, Object>> tree = new ArrayList<>();
        for (JsonNode root : roots) {
            tree.add(toCatNodeFlat(root, childrenByParent, directCounts));
        }
        return tree;
    }

    private Map<String, Object> toCatNodeFlat(JsonNode cat, Map<Long, List<JsonNode>> childrenByParent,
                                              Map<Long, Integer> directCounts) {
        long id = sourceIdOf(cat);
        List<Map<String, Object>> children = new ArrayList<>();
        int count = directCounts.getOrDefault(id, 0);
        for (JsonNode sub : childrenByParent.getOrDefault(id, List.of())) {
            Map<String, Object> child = toCatNodeFlat(sub, childrenByParent, directCounts);
            count += (Integer) child.get("count");
            children.add(child);
        }
        return catNode(id, cat.path("name").asText(""), count, children);
    }

    private Map<String, Object> catNode(long id, String name, int count, List<Map<String, Object>> children) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("id", id);
        node.put("name", name);
        node.put("count", count);
        if (!children.isEmpty()) {
            node.put("children", children);
        }
        return node;
    }
}
