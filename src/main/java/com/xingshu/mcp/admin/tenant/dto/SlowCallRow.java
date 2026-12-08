package com.xingshu.mcp.admin.tenant.dto;

import lombok.Data;

/**
 * 慢调用聚合行（PRD L-9：平均耗时 + 最大耗时 + 次数 Top N）。
 */
@Data
public class SlowCallRow {

    private String toolName;

    private String serverGroup;

    private Long calls;

    private Long avgMs;

    private Long maxMs;
}
