package com.xingshu.mcp.admin.auth.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * SSO 回调请求：授权码（一次性、5 分钟有效）。
 */
@Data
public class SsoCallbackRequest {

    @NotBlank(message = "code 不能为空")
    private String code;
}
