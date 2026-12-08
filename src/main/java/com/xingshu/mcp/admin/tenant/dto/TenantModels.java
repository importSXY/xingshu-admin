package com.xingshu.mcp.admin.tenant.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 租户 / 密钥 / 分组限额 / 调用明细的接口模型（契约见 PRD §7、§8）。
 */
public final class TenantModels {

    private TenantModels() {
    }

    /* ===================== 租户 ===================== */

    @Data
    public static class TenantView {
        private Long id;
        private String name;
        /** ENABLED / DISABLED */
        private String status;
        private String note;
        private long keyCount;
        private String createdAt;
    }

    @Data
    public static class TenantRequest {
        @NotBlank(message = "租户名不能为空")
        @Size(max = 128, message = "租户名最长 128 字符")
        private String name;

        @Size(max = 512, message = "备注最长 512 字符")
        private String note;
    }

    @Data
    public static class TenantStatusRequest {
        @NotBlank(message = "状态不能为空")
        private String status;
    }

    /* ===================== 分组限额 ===================== */

    @Data
    public static class GroupView {
        private String name;
        private String endpoint;
        private int serviceCount;
        /** 已授权（未吊销）的密钥数 */
        private int activeKeys;
        /** Σ 已授权密钥 rpm */
        private int keysRpm;
        /** 生效总阀：覆盖值优先，否则 Σ 密钥 rpm */
        private int effectiveRpm;
        /** 是否被显式覆盖 */
        private boolean overridden;
    }

    @Data
    public static class GroupLimitRequest {
        /** null 表示恢复默认（Σ 密钥 rpm） */
        private Integer rpm;
    }

    /* ===================== 密钥 ===================== */

    @Data
    public static class ApiKeyView {
        private Long id;
        private Long tenantId;
        private String tenantName;
        private String name;
        /** 展示前缀（明文前 16 位） */
        private String prefix;
        private int rpm;
        private String expiresAt;
        /** ACTIVE / ROTATING / REVOKED / EXPIRED */
        private String status;
        private String lastUsedAt;
        private String note;
        private String createdAt;
        private List<String> groups = new ArrayList<>();
    }

    @Data
    public static class IssuedKeyView {
        private Long id;
        private Long tenantId;
        private String tenantName;
        private String name;
        /** 明文仅此一次返回 */
        private String plaintext;
        private String prefix;
        private int rpm;
        private String expiresAt;
        private List<String> groups = new ArrayList<>();
    }

    @Data
    public static class KeyIssueRequest {
        @NotBlank(message = "密钥名称不能为空")
        @Size(max = 128, message = "密钥名称最长 128 字符")
        private String name;

        @NotNull(message = "请选择租户")
        private Long tenantId;

        @NotEmpty(message = "至少授权一个分组")
        private List<String> groups;

        /** 默认 600 */
        private Integer rpm;

        /** null 表示永久有效 */
        private Integer expiresInDays;

        @Size(max = 512, message = "备注最长 512 字符")
        private String note;
    }

    @Data
    public static class KeyGroupsRequest {
        /** 允许为空：等于全拒，用于临时冻结 */
        private List<String> groups = new ArrayList<>();
    }

    /* ===================== 调用明细 ===================== */

    @Data
    public static class CallLogView {
        private Long id;
        private String requestId;
        private String calledAt;
        private String instanceId;
        private String method;
        private String toolName;
        private String service;
        private String serverGroup;
        private Long tenantId;
        private String tenantName;
        private Long apiKeyId;
        private String keyPrefix;
        private String clientName;
        private String remoteAddr;
        private String userAgent;
        private String resultCode;
        private boolean error;
        private String rejectReason;
        private int latencyMs;
        private int responseBytes;
    }

    /** 链路节点：edge → auth → gateway → service */
    @Data
    public static class CallChainNode {
        private String name;
        private String detail;
        private long costMs;
        private boolean failed;
    }

    @Data
    public static class CallLogDetailView {
        private CallLogView log;
        private List<CallChainNode> chain = new ArrayList<>();
    }

    @Data
    public static class SlowCallView {
        private String toolName;
        private String serverGroup;
        private long calls;
        private long avgMs;
        private long maxMs;
    }

    /** 指标卡：窗口内的拦截与 429 次数 */
    @Data
    public static class CallStatsView {
        private long total;
        private long blocked;
        private long throttled;
    }

    @Data
    public static class CallLogIngestRequest {
        private String instanceId;
        private List<CallLogIngestItem> logs = new ArrayList<>();
    }

    /** 网关上报的单条明细（PRD §10.5） */
    @Data
    public static class CallLogIngestItem {
        private String requestId;
        private LocalDateTime calledAt;
        private String method;
        private String toolName;
        private String service;
        private String serverGroup;
        private Long tenantId;
        private String tenantName;
        private Long apiKeyId;
        private String keyPrefix;
        private String clientName;
        private String remoteAddr;
        private String userAgent;
        private String resultCode;
        private boolean error;
        private String rejectReason;
        private int latencyMs;
        private int responseBytes;
    }
}
