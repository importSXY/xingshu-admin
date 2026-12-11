package com.xingshu.mcp.admin.ai.dto;

import java.util.List;
import java.util.Map;

/**
 * AI 辅助接口的请求/响应模型。
 *
 * <p>约定：所有响应都带 {@code available} 与 {@code reason}，前端据此决定「置灰 + 说明原因」
 * 而不是弹错误框——AI 不可用属于常态，不是异常。</p>
 *
 * <p>{@code suggestionId} 指向 {@code ai_suggestions} 里的记录，前端在采纳/忽略时回传状态，
 * 用于计算采纳率；为空表示本次结果未落库（AI 关闭或落库失败，不影响使用）。</p>
 */
public final class AiModels {

    private AiModels() {
    }

    /* ---- 5.1 工具名语义化 ---- */

    /** 一条待命名的接口。key 由调用方给（前端用行下标），原样回传便于对齐。 */
    public record NameInput(String key, String method, String path, String title,
                            List<String> paramNames) {
    }

    /**
     * @param existingNames 草稿内 / 目标服务已有的工具名，用于去重
     */
    public record NameRequest(String serviceName, List<String> existingNames, List<NameInput> tools) {
    }

    public record NameSuggestion(String key, String name, String reason, Double confidence,
                                 boolean deduped) {
    }

    public record NameResponse(boolean available, String reason, List<NameSuggestion> suggestions,
                               List<String> failedKeys, Long suggestionId) {
        public static NameResponse unavailable(String reason, List<String> failedKeys) {
            return new NameResponse(false, reason, List.of(), failedKeys, null);
        }
    }

    /** 落库后回放用的载荷：只存最终结果，不存模型原始输出。 */
    public record StoredNames(List<NameSuggestion> suggestions, List<String> failedKeys) {
    }

    /* ---- 5.2 参数描述补全 ---- */

    public record ParamInput(String name, String type, boolean required, String description) {
    }

    /**
     * @param overwriteExisting true 时连已有描述一起重写；false 时只补占位/空描述
     */
    public record ParamRequest(String method, String path, String title, List<ParamInput> params,
                               boolean overwriteExisting) {
    }

    public record ParamSuggestion(String name, String description, String original,
                                  boolean placeholder) {
    }

    public record ParamResponse(boolean available, String reason, List<ParamSuggestion> descriptions,
                                List<String> failedNames, Long suggestionId) {
        public static ParamResponse unavailable(String reason, List<String> failedNames) {
            return new ParamResponse(false, reason, List.of(), failedNames, null);
        }
    }

    public record StoredParams(List<ParamSuggestion> descriptions, List<String> failedNames) {
    }

    /* ---- 5.3 模板修复 ---- */

    /**
     * @param errors 校验器给出的错误原文，模型只据此定位问题，不重新解释规则
     */
    public record TemplateRepairRequest(Map<String, Object> inputSchema,
                                        Map<String, Object> requestTemplate,
                                        List<String> errors) {
    }

    /**
     * @param changed         是否真的改了东西；false 表示模型认为模版没问题
     * @param requestTemplate 修复后的 requestTemplate（inputSchema 不在其中，模型改不到）
     * @param notes           改动说明，最多 3 条
     */
    public record TemplateRepair(boolean changed, Map<String, Object> requestTemplate,
                                 List<String> notes) {
    }

    public record TemplateRepairResponse(boolean available, String reason, Long suggestionId,
                                         TemplateRepair repair) {
        public static TemplateRepairResponse unavailable(String reason) {
            return new TemplateRepairResponse(false, reason, null, null);
        }
    }

    /* ---- 工具描述生成（做什么 / 何时用 / 返回什么 / 注意事项） ---- */

    /** 生成工具描述所需的接口元数据：只有路径、方法、标题与参数名，不含示例值。 */
    public record ToolDescRequest(String method, String path, String title, List<ParamInput> params) {
    }

    /**
     * 四段结构化描述。
     *
     * @param audience 做什么，必填
     * @param whenToUse 何时用，可为空（拼装时系统补「当…时使用」）
     * @param returns 返回什么，可为空
     * @param cautions 注意事项 / 前置条件，可为空
     */
    public record ToolDescSuggestion(String audience, String whenToUse, String returns, String cautions) {
    }

    public record ToolDescResponse(boolean available, String reason, ToolDescSuggestion suggestion,
                                   Long suggestionId) {
        public static ToolDescResponse unavailable(String reason) {
            return new ToolDescResponse(false, reason, null, null);
        }
    }

    /* ---- 5.5 工具语义查重 ---- */

    /** 参与比对的一个工具：只有名字与描述，schema 与模版一律不外发。 */
    public record DupTool(String name, String description) {
    }

    /**
     * @param existingTools 目标服务已有的工具
     * @param draftTools    本次要发布的工具
     */
    public record DupRequest(String serviceName, List<DupTool> existingTools, List<DupTool> draftTools) {
    }

    /**
     * 一对疑似重复的工具。
     *
     * @param draftName    草稿侧工具名（原样回传输入）
     * @param existingName 重复对象的工具名
     * @param scope        {@code existing} 与目标服务已有工具重复；{@code draft} 草稿之间互相重复
     * @param reason       一句话依据
     */
    public record DupPair(String draftName, String existingName, String scope, String reason,
                          Double confidence) {
    }

    /**
     * @param truncated 工具数超过单次比对上限，只比对了前若干条
     */
    public record DupResponse(boolean available, String reason, List<DupPair> pairs, boolean truncated,
                              Long suggestionId) {
        public static DupResponse unavailable(String reason) {
            return new DupResponse(false, reason, List.of(), false, null);
        }
    }

    /** 落库后回放用的载荷。 */
    public record StoredDups(List<DupPair> pairs, boolean truncated) {
    }

    /* ---- 建议状态与采纳率 ---- */

    /** status 只接受 applied / dismissed */
    public record SuggestionStatusRequest(String status) {
    }

    public record SceneStat(String scene, int total, int applied, int pending, int dismissed,
                            double adoptionRate) {
    }

    public record SuggestionStats(boolean available, int days, int total, int applied, int pending,
                                  int dismissed, double adoptionRate, List<SceneStat> byScene) {
    }
}
