package com.xingshu.mcp.admin.tenant.dto;

import lombok.Data;

/**
 * 调用明细的 5 分钟桶聚合行：桶标签 + 调用次数 + 失败数。
 *
 * <p>桶标签直接由 {@code called_at} 的字面时分截断得出（HH:mm），
 * 不经过 epoch 换算，避免数据库会话时区与 JVM 时区不一致时整条曲线偏移。</p>
 */
@Data
public class CallBucketRow {

    /** 桶起点，格式 HH:mm。 */
    private String bucket;

    private Long calls;

    private Long fails;
}
