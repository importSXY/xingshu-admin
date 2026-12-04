package com.xingshu.mcp.admin.auth.dto;

import lombok.AllArgsConstructor;
import lombok.Data;

/**
 * SSO 配置只读下发（secret 永不下发）。
 */
@Data
@AllArgsConstructor
public class SsoConfigResponse {

    private String ssoUrl;

    private String appid;

    /** 环境标签：TEST/PROD（顶栏徽章） */
    private String envTag;
}
