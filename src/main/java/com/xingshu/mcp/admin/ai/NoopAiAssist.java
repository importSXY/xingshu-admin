package com.xingshu.mcp.admin.ai;

import com.xingshu.mcp.admin.ai.dto.AiModels.DupPair;
import com.xingshu.mcp.admin.ai.dto.AiModels.DupTool;
import com.xingshu.mcp.admin.ai.dto.AiModels.NameInput;
import com.xingshu.mcp.admin.ai.dto.AiModels.NameSuggestion;
import com.xingshu.mcp.admin.ai.dto.AiModels.ParamInput;
import com.xingshu.mcp.admin.ai.dto.AiModels.ParamSuggestion;
import com.xingshu.mcp.admin.ai.dto.AiModels.TemplateRepair;
import com.xingshu.mcp.admin.ai.dto.AiModels.ToolDescSuggestion;
import com.xingshu.mcp.admin.spi.AiAssist;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 未启用 AI 时的空实现：所有方法返回空结果，能力探测给出可读原因。
 *
 * <p>它的存在保证上层无需判空分支——AI 关闭时页面与未接入 AI 时完全一致，
 * 只是相关按钮不出现（前端按 {@code capabilities.ai.available} 隐藏）。</p>
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "xingshu.ai", name = "enabled", havingValue = "false", matchIfMissing = true)
public class NoopAiAssist implements AiAssist {

    @Override
    public String id() {
        return "none";
    }

    @Override
    public boolean available() {
        return false;
    }

    @Override
    public String unavailableReason() {
        return "未开启 AI 辅助（xingshu.ai.enabled=false）";
    }

    @Override
    public List<NameSuggestion> suggestToolNames(List<NameInput> tools) {
        log.debug("AI 未启用，跳过工具名建议（{} 条）", tools == null ? 0 : tools.size());
        return List.of();
    }

    @Override
    public List<ParamSuggestion> fillParamDescriptions(String method, String path, String title,
                                                       List<ParamInput> params) {
        log.debug("AI 未启用，跳过参数描述补全: {} {}", method, path);
        return List.of();
    }

    @Override
    public TemplateRepair repairTemplate(Map<String, Object> requestTemplate,
                                         Map<String, Object> inputSchema,
                                         List<String> errors) {
        log.debug("AI 未启用，跳过模版修复（{} 条错误）", errors == null ? 0 : errors.size());
        return null;
    }

    @Override
    public ToolDescSuggestion suggestToolDescription(String method, String path, String title,
                                                     List<ParamInput> params) {
        log.debug("AI 未启用，跳过工具描述生成: {} {}", method, path);
        return null;
    }

    @Override
    public List<DupPair> detectDuplicates(List<DupTool> existingTools, List<DupTool> draftTools,
                                          String serviceName) {
        log.debug("AI 未启用，跳过语义查重（{} 个草稿工具）", draftTools == null ? 0 : draftTools.size());
        return List.of();
    }
}
