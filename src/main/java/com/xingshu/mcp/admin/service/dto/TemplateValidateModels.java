package com.xingshu.mcp.admin.service.dto;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 模版校验请求/响应。
 */
public final class TemplateValidateModels {

    private TemplateValidateModels() {
    }

    @Data
    public static class ValidateRequest {
        /** 协议转化模版（json-go-template 内容） */
        private Map<String, Object> requestTemplate;
        /** 工具入参 Schema（交叉校验用） */
        private Map<String, Object> inputSchema;
    }

    @Data
    public static class ValidateResult {
        private boolean valid;
        private List<String> errors = new ArrayList<>();
        private List<String> warnings = new ArrayList<>();
    }
}
