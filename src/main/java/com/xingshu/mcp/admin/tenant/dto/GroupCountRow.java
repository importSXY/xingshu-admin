package com.xingshu.mcp.admin.tenant.dto;

import lombok.Data;

/**
 * 分组服务数聚合行。
 */
@Data
public class GroupCountRow {

    private String serverGroup;

    private Long serviceCount;
}
