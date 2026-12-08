package com.xingshu.mcp.admin.tenant.dto;

import lombok.Data;

/**
 * 指标卡聚合行：窗口内失败（被拦截）与 429 次数。
 */
@Data
public class CallStatsRow {

    private Long total;

    private Long blocked;

    private Long throttled;
}
