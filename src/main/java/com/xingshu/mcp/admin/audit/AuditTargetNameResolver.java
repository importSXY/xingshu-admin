package com.xingshu.mcp.admin.audit;

import com.xingshu.mcp.admin.audit.entity.AuditLog;
import com.xingshu.mcp.admin.system.entity.GatewayInstance;
import com.xingshu.mcp.admin.system.entity.User;
import com.xingshu.mcp.admin.system.mapper.GatewayInstanceMapper;
import com.xingshu.mcp.admin.system.mapper.UserMapper;
import com.xingshu.mcp.admin.apidoc.entity.ImportDraft;
import com.xingshu.mcp.admin.apidoc.entity.ApiDocSourceConfig;
import com.xingshu.mcp.admin.apidoc.mapper.ImportDraftMapper;
import com.xingshu.mcp.admin.apidoc.mapper.ApiDocSourceConfigMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 审计"对象"列名称解析：targetId 中的内部数字 ID（用户/网关实例/接口来源/导入草稿）
 * 在分页返回前批量解析为显示名，写入 {@link AuditLog#getTargetName()}（非持久化）。
 * 解析不到（对象已删除等）保持 null，由前端回退为原始 ID 展示。
 *
 * <p>兼容历史数据：来源类型旧值 {@code yapi-project} 与旧动作 {@code yapi.project.*}
 * 仍按下表解析，保证改名前的审计记录照常显示对象名。</p>
 */
@Component
@RequiredArgsConstructor
public class AuditTargetNameResolver {

    private final UserMapper userMapper;
    private final GatewayInstanceMapper gatewayInstanceMapper;
    private final ApiDocSourceConfigMapper sourceConfigMapper;
    private final ImportDraftMapper importDraftMapper;

    public void enrich(List<AuditLog> rows) {
        if (rows == null || rows.isEmpty()) {
            return;
        }
        // 第一遍：收集各类型的数字 ID
        Set<Long> userIds = new HashSet<>();
        Set<Long> instanceIds = new HashSet<>();
        Set<Long> sourceIds = new HashSet<>();
        Set<Long> draftIds = new HashSet<>();
        for (AuditLog row : rows) {
            Long id = numericIdOf(row.getTargetId());
            if (id == null) {
                continue;
            }
            switch (row.getTargetType()) {
                case "user" -> userIds.add(id);
                case "instance" -> instanceIds.add(id);
                case "api-doc-source", "yapi-project" -> sourceIds.add(id);
                case "draft" -> {
                    // draft.create 的 targetId 记的是来源 ID，其余动作记草稿 ID
                    if ("draft.create".equals(row.getAction())) {
                        sourceIds.add(id);
                    } else {
                        draftIds.add(id);
                    }
                }
                default -> {
                }
            }
        }

        // 批量加载（草稿无名称，需连带其来源项目一起解析）
        Map<Long, ImportDraft> drafts = loadDrafts(draftIds);
        drafts.values().forEach(d -> {
            if (d.getSourceId() != null) {
                sourceIds.add(d.getSourceId());
            }
        });
        Map<Long, String> sourceNames = loadSourceNames(sourceIds);
        Map<Long, String> users = loadUserNames(userIds);
        Map<Long, String> instances = loadInstanceNames(instanceIds);

        // 第二遍：回填显示名
        for (AuditLog row : rows) {
            Long id = numericIdOf(row.getTargetId());
            if (id == null) {
                continue;
            }
            switch (row.getTargetType()) {
                case "user" -> row.setTargetName(users.get(id));
                case "instance" -> row.setTargetName(instances.get(id));
                case "api-doc-source", "yapi-project" -> row.setTargetName(sourceNames.get(id));
                case "draft" -> row.setTargetName("draft.create".equals(row.getAction())
                        ? sourceNames.get(id)
                        : draftName(drafts.get(id), sourceNames));
                default -> {
                }
            }
        }
    }

    /** 草稿没有名称：优先目标 MCP 服务名（发布时回填），未回填则取接口来源名。 */
    private static String draftName(ImportDraft draft, Map<Long, String> sourceNames) {
        if (draft == null) {
            return null;
        }
        if (StringUtils.hasText(draft.getTargetMcpService())) {
            return draft.getTargetMcpService();
        }
        return sourceNames.get(draft.getSourceId());
    }

    /**
     * 提取 targetId 的数字 ID 前缀。约定：
     * 纯数字（user/api-doc-source/instance 的 update、delete）；
     * "{id}/{tool}"（debug.invoke）；"{id}->{service}"（draft.publish）；
     * 非数字开头（服务名、baseUrl 等本身就是标识）返回 null，无需解析。
     */
    private static Long numericIdOf(String targetId) {
        if (targetId == null || targetId.isEmpty() || !Character.isDigit(targetId.charAt(0))) {
            return null;
        }
        int end = 0;
        while (end < targetId.length() && Character.isDigit(targetId.charAt(end))) {
            end++;
        }
        try {
            return Long.parseLong(targetId.substring(0, end));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private Map<Long, ImportDraft> loadDrafts(Set<Long> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<Long, ImportDraft> map = new HashMap<>();
        importDraftMapper.selectBatchIds(ids).forEach(d -> map.put(d.getId(), d));
        return map;
    }

    private Map<Long, String> loadSourceNames(Set<Long> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<Long, String> map = new HashMap<>();
        sourceConfigMapper.selectBatchIds(ids).forEach(p -> map.put(p.getId(), p.getName()));
        return map;
    }

    private Map<Long, String> loadUserNames(Set<Long> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<Long, String> map = new HashMap<>();
        // 姓名为空时回退邮箱
        userMapper.selectBatchIds(ids).forEach(u ->
                map.put(u.getId(), StringUtils.hasText(u.getName()) ? u.getName() : u.getEmail()));
        return map;
    }

    private Map<Long, String> loadInstanceNames(Set<Long> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<Long, String> map = new HashMap<>();
        gatewayInstanceMapper.selectBatchIds(ids).forEach(i -> map.put(i.getId(), i.getName()));
        return map;
    }
}
