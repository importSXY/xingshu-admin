package com.xingshu.mcp.admin.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.ErrorCode;
import com.xingshu.mcp.admin.service.dto.ServiceModels.ToolDescriptionParts;
import com.xingshu.mcp.admin.service.entity.ToolDescription;
import com.xingshu.mcp.admin.service.mapper.ToolDescriptionMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 工具结构化描述的读写与拼装。
 *
 * <p>描述拆成「做什么 / 何时用 / 返回什么 / 注意事项」四个短字段，保存工具时拼装成
 * MCP 的 {@code tools[].description}。拼装是确定性文本生成，便于单测与回放；
 * 存结构而不存成品文本，是为了编辑态可回显、后续可交给 AI 优化。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ToolDescriptionService {

    /** 拼装后的总长上限：部分客户端对 description 长度敏感。 */
    public static final int MAX_TOTAL_LENGTH = 600;

    private static final String SOURCE_MANUAL = "manual";

    /** 已自带条件词的开头，不再追加「当」，否则会拼成「当如果…」。 */
    private static final Pattern CONDITION_PREFIX = Pattern.compile("^(?:若|如果|一旦|在)");

    private final ToolDescriptionMapper mapper;

    // ------------------------------------------------------------------
    // 拼装
    // ------------------------------------------------------------------

    /**
     * 拼装描述。四个字段全空返回 {@code null}，调用方据此回退到原始 description。
     *
     * @throws BizException 「做什么」为空或拼装结果超长
     */
    public String compose(ToolDescriptionParts parts) {
        if (parts == null) {
            return null;
        }
        String audience = normalize(parts.getAudience());
        String whenToUse = normalize(parts.getWhenToUse());
        String returns = normalize(parts.getReturns());
        String cautions = normalize(parts.getCautions());
        if (!StringUtils.hasText(audience) && !StringUtils.hasText(whenToUse)
                && !StringUtils.hasText(returns) && !StringUtils.hasText(cautions)) {
            return null;
        }
        if (!StringUtils.hasText(audience)) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "工具描述的「做什么」不能为空");
        }

        StringBuilder sb = new StringBuilder();
        sb.append(stripEnd(audience)).append('。');
        if (StringUtils.hasText(whenToUse)) {
            sb.append(whenClause(whenToUse)).append('。');
        }
        if (StringUtils.hasText(returns)) {
            String text = stripEnd(returns);
            if (!text.startsWith("返回")) {
                text = "返回" + text;
            }
            sb.append(text).append('。');
        }
        if (StringUtils.hasText(cautions)) {
            String text = stripEnd(cautions);
            sb.append(text.startsWith("注意") ? text : "注意：" + text).append('。');
        }

        String composed = sb.toString();
        if (composed.length() > MAX_TOTAL_LENGTH) {
            throw new BizException(ErrorCode.VALIDATION_ERROR,
                    "工具描述拼装后 " + composed.length() + " 字，超过上限 " + MAX_TOTAL_LENGTH
                            + "，请精简「何时用」或「返回什么」");
        }
        return composed;
    }

    /**
     * 「何时用」补全为「当…时使用」。
     *
     * <p>用户常自己写出时间词（「…的时候」「…时」），若无条件再追加「时使用」
     * 会得到「…的时候时使用」这种病句，所以先识别尾部时间词再决定补什么。</p>
     */
    private String whenClause(String whenToUse) {
        String text = stripEnd(whenToUse);
        if (!text.startsWith("当") && !CONDITION_PREFIX.matcher(text).find()) {
            text = "当" + text;
        }
        if (text.endsWith("时使用") || text.endsWith("时调用")) {
            return text;
        }
        if (text.endsWith("的时候")) {
            return text.substring(0, text.length() - 3) + "时使用";
        }
        if (text.endsWith("时候")) {
            return text.substring(0, text.length() - 2) + "时使用";
        }
        if (text.endsWith("时") || text.endsWith("情况下")) {
            return text + "使用";
        }
        return text + "时使用";
    }

    /** 多空白（含换行）压成单空格并去首尾空白。 */
    private String normalize(String text) {
        if (text == null) {
            return "";
        }
        return text.replaceAll("\\s+", " ").trim();
    }

    /** 去掉末尾标点，避免拼装后出现「。。」或「，。」。 */
    private String stripEnd(String text) {
        return text.replaceAll("[。.；;，,、\\s]+$", "");
    }

    // ------------------------------------------------------------------
    // 读写
    // ------------------------------------------------------------------

    /** 保存结构化描述；全空则删除已有记录（避免残留旧数据回显）。 */
    public void save(String serviceName, String toolName, ToolDescriptionParts parts, String source) {
        if (parts == null || compose(parts) == null) {
            return;
        }
        ToolDescription entity = find(serviceName, toolName);
        if (entity == null) {
            entity = new ToolDescription();
            entity.setServiceName(serviceName);
            entity.setToolName(toolName);
            fill(entity, parts);
            entity.setSource(StringUtils.hasText(source) ? source : SOURCE_MANUAL);
            mapper.insert(entity);
            return;
        }
        fill(entity, parts);
        if (StringUtils.hasText(source)) {
            entity.setSource(source);
        }
        mapper.updateById(entity);
    }

    /** 删除单个工具的描述记录。 */
    public void remove(String serviceName, String toolName) {
        mapper.delete(Wrappers.<ToolDescription>lambdaQuery()
                .eq(ToolDescription::getServiceName, serviceName)
                .eq(ToolDescription::getToolName, toolName));
    }

    /** 服务整体删除时清理，避免脏数据。 */
    public void removeByService(String serviceName) {
        mapper.delete(Wrappers.<ToolDescription>lambdaQuery()
                .eq(ToolDescription::getServiceName, serviceName));
    }

    /** 单个工具的结构化描述，可能为空。 */
    public ToolDescriptionParts findParts(String serviceName, String toolName) {
        return toParts(find(serviceName, toolName));
    }

    /** 批量读取某服务的全部描述，供工具列表回显（避免逐条查询）。 */
    public Map<String, ToolDescriptionParts> partsMap(String serviceName) {
        List<ToolDescription> rows = mapper.selectList(Wrappers.<ToolDescription>lambdaQuery()
                .eq(ToolDescription::getServiceName, serviceName));
        Map<String, ToolDescriptionParts> map = new HashMap<>();
        for (ToolDescription row : rows) {
            map.put(row.getToolName(), toParts(row));
        }
        return map;
    }

    private ToolDescription find(String serviceName, String toolName) {
        return mapper.selectOne(Wrappers.<ToolDescription>lambdaQuery()
                .eq(ToolDescription::getServiceName, serviceName)
                .eq(ToolDescription::getToolName, toolName)
                .last("limit 1"));
    }

    private void fill(ToolDescription entity, ToolDescriptionParts parts) {
        entity.setAudience(trimToEmpty(parts.getAudience()));
        entity.setWhenToUse(trimToEmpty(parts.getWhenToUse()));
        entity.setReturns(trimToEmpty(parts.getReturns()));
        entity.setCautions(trimToEmpty(parts.getCautions()));
    }

    private String trimToEmpty(String text) {
        return text == null ? "" : text.trim();
    }

    private ToolDescriptionParts toParts(ToolDescription entity) {
        if (entity == null) {
            return null;
        }
        ToolDescriptionParts parts = new ToolDescriptionParts();
        parts.setAudience(entity.getAudience());
        parts.setWhenToUse(entity.getWhenToUse());
        parts.setReturns(entity.getReturns());
        parts.setCautions(entity.getCautions());
        parts.setSource(entity.getSource());
        return parts;
    }
}
