package com.xingshu.mcp.admin.service;

import com.xingshu.mcp.admin.common.Result;
import com.xingshu.mcp.admin.service.dto.TemplateValidateModels.ValidateRequest;
import com.xingshu.mcp.admin.service.dto.TemplateValidateModels.ValidateResult;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 协议转化模版校验（03 篇 §4.4）：编辑器实时校验 + 保存前校验共用。
 */
@RestController
@RequestMapping("/api/v1/templates")
@RequiredArgsConstructor
public class TemplateController {

    private final TemplateValidator templateValidator;

    @PostMapping("/validate")
    public Result<ValidateResult> validate(@RequestBody ValidateRequest request) {
        return Result.ok(templateValidator.validate(request.getRequestTemplate(), request.getInputSchema()));
    }
}
