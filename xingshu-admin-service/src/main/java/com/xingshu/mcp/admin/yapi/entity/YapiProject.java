package com.xingshu.mcp.admin.yapi.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * YApi 项目配置：token AES-256 加密存储。
 */
@Data
@TableName("yapi_projects")
public class YapiProject {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String name;

    /** YApi 站点地址，如 https://yapi.example.com */
    private String baseUrl;

    /** YApi 项目 ID */
    private Long projectId;

    /** AES-256 密文 */
    private String tokenCipher;

    private String createdBy;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
