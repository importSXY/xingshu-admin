package com.xingshu.mcp.admin.auth.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * OIDC 回调后一次性票据换取平台 JWT 的请求。
 */
@Data
public class OidcExchangeRequest {

    @NotBlank(message = "ticket 不能为空")
    private String ticket;
}
