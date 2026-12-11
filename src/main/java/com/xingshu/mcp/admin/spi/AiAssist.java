package com.xingshu.mcp.admin.spi;

import com.xingshu.mcp.admin.ai.dto.AiModels.DupPair;
import com.xingshu.mcp.admin.ai.dto.AiModels.DupTool;
import com.xingshu.mcp.admin.ai.dto.AiModels.NameInput;
import com.xingshu.mcp.admin.ai.dto.AiModels.NameSuggestion;
import com.xingshu.mcp.admin.ai.dto.AiModels.ParamInput;
import com.xingshu.mcp.admin.ai.dto.AiModels.ParamSuggestion;
import com.xingshu.mcp.admin.ai.dto.AiModels.TemplateRepair;
import com.xingshu.mcp.admin.ai.dto.AiModels.ToolDescSuggestion;

import java.util.List;
import java.util.Map;

/**
 * AI 辅助扩展点（SPI）：一个能力对应一个方法，只产出建议，不直接写入任何事实源。
 *
 * <p>与 {@link McpRegistry} / {@link ServiceListStore} 同构：未配置时装配
 * {@code NoopAiAssist}（{@code available=false}），业务层无需分支。</p>
 *
 * <p>实现方不做业务校验（工具名合法性、参数白名单、去重都在
 * {@code AiAssistService} 里做），以便换模型时行为一致。</p>
 */
public interface AiAssist {

    /** 实现标识，用于能力探测与排障，如 openai-compatible。 */
    String id();

    /** 是否已完成配置、可发起调用。 */
    boolean available();

    /** 不可用原因（available() 为 true 时返回 null），直接用于前端提示。 */
    String unavailableReason();

    /**
     * 批量建议工具名。实现只负责「按提示词取回模型输出」，返回值不保证合法，
     * 调用方必须再做 {@code ToolNameValidator} 与去重。
     */
    List<NameSuggestion> suggestToolNames(List<NameInput> tools);

    /**
     * 为单个接口的参数补描述。只允许返回入参里出现过的参数名，
     * 调用方按白名单过滤，避免模型凭空造参数。
     */
    List<ParamSuggestion> fillParamDescriptions(String method, String path, String title,
                                                List<ParamInput> params);

    /**
     * 按校验错误修复 requestTemplate。实现方只负责「照错修理」，
     * 修复结果是否可用由调用方重跑 {@code TemplateValidator} 判定。
     *
     * @param requestTemplate 原模版（已脱敏）
     * @param inputSchema     入参 schema，模型只读不改
     * @param errors          {@code TemplateValidator} 的错误列表
     */
    TemplateRepair repairTemplate(Map<String, Object> requestTemplate,
                                 Map<String, Object> inputSchema,
                                 List<String> errors);

    /**
     * 生成工具描述的四段文字。实现方只产出文字，长度裁剪、空值与必填校验
     * 由调用方负责，避免换模型后行为不一致。
     *
     * @param method 请求方法
     * @param path   已脱敏的接口路径
     * @param title  接口标题，可为空
     * @param params 入参元数据（名称/类型/是否必填/已有描述）
     */
    ToolDescSuggestion suggestToolDescription(String method, String path, String title,
                                              List<ParamInput> params);

    /**
     * 找出语义重复的工具（同一件事的两种封装）。实现只负责判断，
     * 名字白名单、去重、条数上限都由调用方处理。
     *
     * @param existingTools 目标服务已有工具（名字 + 描述）
     * @param draftTools    本次要发布的工具（名字 + 描述）
     * @param serviceName   目标服务名，仅作上下文
     */
    List<DupPair> detectDuplicates(List<DupTool> existingTools, List<DupTool> draftTools,
                                   String serviceName);
}
