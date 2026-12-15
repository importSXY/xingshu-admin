package com.xingshu.mcp.admin.auth.dto;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.Map;

/**
 * 身份源配置视图：敏感凭据仅回显掩码。
 */
@Data
public class IdentityProviderView {

    private Long id;
    private String code;
    private String name;
    private String type;
    private Boolean enabled;
    private Integer sortOrder;
    private Map<String, Object> config;
    private boolean hasSecret;
    private String secretHint;
    private String createdBy;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
