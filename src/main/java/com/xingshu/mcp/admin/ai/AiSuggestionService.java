package com.xingshu.mcp.admin.ai;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xingshu.mcp.admin.ai.dto.AiModels.SceneStat;
import com.xingshu.mcp.admin.ai.dto.AiModels.SuggestionStats;
import com.xingshu.mcp.admin.ai.entity.AiSuggestion;
import com.xingshu.mcp.admin.ai.mapper.AiSuggestionMapper;
import com.xingshu.mcp.admin.auth.SecurityUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * AI 建议留存：写入、复用、状态回写与采纳率统计。
 *
 * <p>这一层刻意做成「永不抛错」——建表脚本没跑、库抖动都不该让 AI 功能整体不可用，
 * 失败只降级为「本次结果不落库、不可复用」。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiSuggestionService {

    public static final String STATUS_PENDING = "pending";
    public static final String STATUS_APPLIED = "applied";
    public static final String STATUS_DISMISSED = "dismissed";

    private final AiSuggestionMapper mapper;
    private final ObjectMapper objectMapper;

    /**
     * 规范化输入的摘要：场景 + 参数 JSON 的 SHA-256。
     * 摘要失败返回 null，调用方据此放弃复用（宁可多调一次模型，也不要错误命中）。
     */
    public String digest(String scene, Object payload) {
        try {
            String json = objectMapper.writeValueAsString(payload);
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest((scene + '|' + json).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            log.debug("AI 建议摘要计算失败，跳过复用: {}", e.getMessage());
            return null;
        }
    }

    /** 命中「已采纳」的同输入记录时直接复用，不重复计费。 */
    public Optional<AiSuggestion> findReusable(String scene, String inputDigest) {
        if (inputDigest == null) {
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(mapper.selectOne(Wrappers.<AiSuggestion>query()
                    .eq("scene", scene)
                    .eq("input_digest", inputDigest)
                    .eq("status", STATUS_APPLIED)
                    .orderByDesc("applied_at")
                    .last("limit 1")));
        } catch (Exception e) {
            log.debug("AI 建议复用查询失败，按未命中处理: {}", e.getMessage());
            return Optional.empty();
        }
    }

    /** 落一条 pending 建议，返回主键；失败返回 null（调用方不因此报错）。 */
    public Long record(String scene, String targetType, String targetId, String serviceName,
                       String toolName, String inputDigest, Object payload, String provider,
                       String model) {
        if (inputDigest == null) {
            return null;
        }
        try {
            AiSuggestion entity = new AiSuggestion();
            entity.setScene(scene);
            entity.setTargetType(targetType == null ? "" : targetType);
            entity.setTargetId(targetId == null ? "" : truncate(targetId));
            entity.setServiceName(serviceName == null ? "" : truncate(serviceName));
            entity.setToolName(toolName == null ? "" : truncate(toolName));
            entity.setInputDigest(inputDigest);
            entity.setSuggestionJson(objectMapper.writeValueAsString(payload));
            entity.setProvider(provider == null ? "" : provider);
            entity.setModel(model == null ? "" : truncate(model));
            entity.setStatus(STATUS_PENDING);
            entity.setCreatedBy(SecurityUtils.currentEmailOrUnknown());
            entity.setCreatedAt(LocalDateTime.now());
            mapper.insert(entity);
            return entity.getId();
        } catch (Exception e) {
            log.warn("AI 建议落库失败（不影响本次使用）: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 回写状态。只允许 pending → applied/dismissed，且状态单向，避免重复计数。
     *
     * @return true 表示本次确实改了状态
     */
    public boolean markStatus(Long id, String status) {
        try {
            var update = Wrappers.<AiSuggestion>update().set("status", status);
            if (STATUS_APPLIED.equals(status)) {
                update.set("applied_at", LocalDateTime.now());
            }
            return mapper.update(null, update.eq("id", id).eq("status", STATUS_PENDING)) > 0;
        } catch (Exception e) {
            log.warn("AI 建议状态回写失败（不影响使用）: {}", e.getMessage());
            return false;
        }
    }

    /** 采纳率 = applied / total（PRD 术语定义），按场景拆分。 */
    public SuggestionStats stats(int days) {
        int window = Math.max(1, Math.min(days, 365));
        LocalDateTime since = LocalDateTime.now().minusDays(window);
        List<AiSuggestion> rows;
        try {
            rows = mapper.selectList(Wrappers.<AiSuggestion>query()
                    .select("scene", "status")
                    .ge("created_at", since));
        } catch (Exception e) {
            log.warn("AI 采纳率统计失败: {}", e.getMessage());
            return new SuggestionStats(false, window, 0, 0, 0, 0, 0, List.of());
        }
        Map<String, int[]> byScene = new LinkedHashMap<>();
        int[] overall = new int[3];
        for (AiSuggestion row : rows) {
            int idx = indexOf(row.getStatus());
            if (idx < 0) {
                continue;
            }
            overall[idx]++;
            byScene.computeIfAbsent(row.getScene(), k -> new int[3])[idx]++;
        }
        List<SceneStat> sceneStats = new ArrayList<>();
        byScene.forEach((scene, counts) -> sceneStats.add(new SceneStat(scene, sum(counts),
                counts[0], counts[1], counts[2], rate(counts[0], sum(counts)))));
        sceneStats.sort((a, b) -> Integer.compare(b.total(), a.total()));
        return new SuggestionStats(true, window, sum(overall), overall[0], overall[1], overall[2],
                rate(overall[0], sum(overall)), sceneStats);
    }

    public static boolean isValidStatus(String status) {
        return STATUS_APPLIED.equals(status) || STATUS_DISMISSED.equals(status);
    }

    private static int indexOf(String status) {
        if (STATUS_APPLIED.equalsIgnoreCase(status)) {
            return 0;
        }
        if (STATUS_PENDING.equalsIgnoreCase(status)) {
            return 1;
        }
        if (STATUS_DISMISSED.equalsIgnoreCase(status)) {
            return 2;
        }
        return -1;
    }

    private static int sum(int[] counts) {
        return counts[0] + counts[1] + counts[2];
    }

    private static double rate(int applied, int total) {
        if (total <= 0) {
            return 0;
        }
        return Math.round(applied * 10000.0 / total) / 10000.0;
    }

    private static String truncate(String value) {
        return value.length() <= 191 ? value : value.substring(0, 191);
    }
}
