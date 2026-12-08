package com.xingshu.mcp.admin.tenant.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 网关租户：仅归属与启停（一个租户可持有多把 API Key）。
 */
@Data
@TableName("gateway_tenants")
public class GatewayTenant {

    public static final String STATUS_ENABLED = "ENABLED";
    public static final String STATUS_DISABLED = "DISABLED";

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 租户名，全局唯一 */
    private String name;

    /** ENABLED / DISABLED */
    private String status;

    private String note;

    private String createdBy;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    public boolean disabled() {
        return STATUS_DISABLED.equalsIgnoreCase(status);
    }
}
