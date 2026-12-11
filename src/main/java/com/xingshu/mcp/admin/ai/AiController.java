package com.xingshu.mcp.admin.ai;

import com.xingshu.mcp.admin.ai.dto.AiModels.DupRequest;
import com.xingshu.mcp.admin.ai.dto.AiModels.DupResponse;
import com.xingshu.mcp.admin.ai.dto.AiModels.NameRequest;
import com.xingshu.mcp.admin.ai.dto.AiModels.NameResponse;
import com.xingshu.mcp.admin.ai.dto.AiModels.ParamRequest;
import com.xingshu.mcp.admin.ai.dto.AiModels.ParamResponse;
import com.xingshu.mcp.admin.ai.dto.AiModels.SuggestionStats;
import com.xingshu.mcp.admin.ai.dto.AiModels.SuggestionStatusRequest;
import com.xingshu.mcp.admin.ai.dto.AiModels.TemplateRepairRequest;
import com.xingshu.mcp.admin.ai.dto.AiModels.TemplateRepairResponse;
import com.xingshu.mcp.admin.ai.dto.AiModels.ToolDescRequest;
import com.xingshu.mcp.admin.ai.dto.AiModels.ToolDescResponse;
import com.xingshu.mcp.admin.audit.Audited;
import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.ErrorCode;
import com.xingshu.mcp.admin.common.Result;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * AI 辅助接口。
 *
 * <p>建议本身不落库到任何下发链路，只记在 {@code ai_suggestions} 里供回放与统计；
 * 采纳与否由人决定，写库仍走原有保存链路。</p>
 */
@RestController
@RequestMapping("/api/v1/ai")
@RequiredArgsConstructor
public class AiController {

    private final AiAssistService aiService;
    private final AiSuggestionService suggestionService;

    /** 5.1 批量建议工具名（也支持单条）。 */
    @PostMapping("/tool-names")
    @PreAuthorize("hasAnyRole('ADMIN','DEVELOPER')")
    public Result<NameResponse> toolNames(@RequestBody NameRequest request) {
        return Result.ok(aiService.suggestToolNames(request));
    }

    /** 5.2 为单个接口补参数描述。 */
    @PostMapping("/param-descriptions")
    @PreAuthorize("hasAnyRole('ADMIN','DEVELOPER')")
    public Result<ParamResponse> paramDescriptions(@RequestBody ParamRequest request) {
        return Result.ok(aiService.fillParamDescriptions(request));
    }

    /** 5.4 生成工具描述（做什么 / 何时用 / 返回什么 / 注意事项）。 */
    @PostMapping("/tool-description")
    @PreAuthorize("hasAnyRole('ADMIN','DEVELOPER')")
    public Result<ToolDescResponse> toolDescription(@RequestBody ToolDescRequest request) {
        return Result.ok(aiService.suggestToolDescription(request));
    }

    /** 5.3 按校验错误修复 requestTemplate；修复结果已重跑校验器。 */
    @PostMapping("/template-repair")
    @PreAuthorize("hasAnyRole('ADMIN','DEVELOPER')")
    public Result<TemplateRepairResponse> templateRepair(@RequestBody TemplateRepairRequest request) {
        return Result.ok(aiService.repairTemplate(request));
    }

    /** 5.5 工具语义查重：只提示疑似重复的配对，不自动改名或合并。 */
    @PostMapping("/duplicate-check")
    @PreAuthorize("hasAnyRole('ADMIN','DEVELOPER')")
    public Result<DupResponse> duplicateCheck(@RequestBody DupRequest request) {
        return Result.ok(aiService.detectDuplicates(request));
    }

    /** 回写建议状态（applied / dismissed），用于采纳率统计。 */
    @PostMapping("/suggestions/{id}/status")
    @PreAuthorize("hasAnyRole('ADMIN','DEVELOPER')")
    @Audited(action = "ai.apply", targetType = "ai-suggestion", targetId = "#id")
    public Result<Boolean> markStatus(@PathVariable Long id,
                                      @RequestBody SuggestionStatusRequest request) {
        String status = request == null ? null : request.status();
        if (!AiSuggestionService.isValidStatus(status)) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "status 只接受 applied 或 dismissed");
        }
        return Result.ok(suggestionService.markStatus(id, status));
    }

    /** 采纳率统计（默认近 30 天）。 */
    @GetMapping("/suggestions/stats")
    @PreAuthorize("hasAnyRole('ADMIN','DEVELOPER')")
    public Result<SuggestionStats> stats(@RequestParam(defaultValue = "30") int days) {
        return Result.ok(suggestionService.stats(days));
    }
}
