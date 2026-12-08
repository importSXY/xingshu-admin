package com.xingshu.mcp.admin.tenant.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * API Key：库中只存 SHA-256 指纹与前缀，明文仅在签发/轮换时返回一次。
 *
 * <p>status 取值：ACTIVE / ROTATING / REVOKED。ROTATING 表示已被轮换，
 * 自 rotatedAt 起 24 小时内仍可用，之后由网关按过期处理。</p>
 */
@Data
@TableName("gateway_api_keys")
public class GatewayApiKey {

    public static final String STATUS_ACTIVE = "ACTIVE";
    public static final String STATUS_ROTATING = "ROTATING";
    public static final String STATUS_REVOKED = "REVOKED";

    /** 轮换宽限期（小时） */
    public static final long ROTATE_GRACE_HOURS = 24;

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private String name;

    /** 明文前 16 位，用于展示与排查 */
    private String keyPrefix;

    /** SHA-256(plaintext) 十六进制小写 */
    private String keyHash;

    /** 密钥级每分钟请求上限 */
    private Integer rpm;

    private LocalDateTime expiresAt;

    /** ACTIVE / ROTATING / REVOKED */
    private String status;

    /** 置为 ROTATING 的时间，宽限期起点 */
    private LocalDateTime rotatedAt;

    private LocalDateTime lastUsedAt;

    private String note;

    private String createdBy;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    public boolean revoked() {
        return STATUS_REVOKED.equalsIgnoreCase(status);
    }

    public boolean rotating() {
        return STATUS_ROTATING.equalsIgnoreCase(status);
    }

    /** 轮换宽限期截止时间；非 ROTATING 返回 null。 */
    public LocalDateTime rotatingUntil() {
        return rotating() && rotatedAt != null ? rotatedAt.plusHours(ROTATE_GRACE_HOURS) : null;
    }

    public boolean expired(LocalDateTime now) {
        LocalDateTime grace = rotatingUntil();
        if (grace != null) {
            return grace.isBefore(now);
        }
        return expiresAt != null && expiresAt.isBefore(now);
    }

    /** 对外可见状态：REVOKED 优先，其次按到期时间计算 EXPIRED。 */
    public String viewStatus(LocalDateTime now) {
        if (STATUS_REVOKED.equalsIgnoreCase(status)) {
            return STATUS_REVOKED;
        }
        return expired(now) ? "EXPIRED" : status;
    }
}
