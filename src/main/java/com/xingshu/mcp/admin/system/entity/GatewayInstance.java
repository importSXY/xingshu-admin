package com.xingshu.mcp.admin.system.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 网关实例：监控轮询与在线调试目标。
 *
 * <p>内部令牌按实例保存：每个网关在配置文件里自定义自己的 token，
 * 管理端在这里登记对应的值，从而一套后台可管理多个不同令牌的网关。</p>
 */
@Data
@TableName("gateway_instances")
public class GatewayInstance {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String name;

    /** 实例地址，如 http://10.0.0.1:8080 */
    private String baseUrl;

    /** 环境标签 test/prod */
    private String envTag;

    /** 手动标记 ENABLED/DISABLED（DISABLED 不参与轮询与调试） */
    private String status;

    /** 内部令牌密文（AES-256-GCM）；仅用于出站调用，绝不返回前端 */
    @JsonIgnore
    private String internalTokenCipher;

    /** 令牌指纹（明文末 4 位），仅用于页面辨识是否更换过 */
    private String internalTokenHint;

    /** 是否已登记令牌；非表字段，查询时由服务层填充 */
    @TableField(exist = false)
    private Boolean hasToken;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
