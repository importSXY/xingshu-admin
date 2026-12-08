package com.xingshu.mcp.admin.apidoc.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 接口来源配置：支持 YApi 与 OpenAPI(Swagger)，凭证 AES-256 加密存储。
 *
 * <p>表名 {@code api_doc_sources}：一行 = 一个接口文档来源，YApi 只是其中一种
 * {@link #sourceType}；来源类型由界面选择，不再依赖部署方的全局 YAPI_BASE_URL。</p>
 */
@Data
@TableName("api_doc_sources")
public class ApiDocSourceConfig {

    /** 来源类型：YApi 项目（token 鉴权 + 项目 ID） */
    public static final String TYPE_YAPI = "YAPI";
    /** 来源类型：OpenAPI / Swagger（含 Apifox、Knife4j、springdoc 等导出的文档） */
    public static final String TYPE_OPENAPI = "OPENAPI";

    @TableId(type = IdType.AUTO)
    private Long id;

    private String name;

    /** YAPI / OPENAPI，见 {@link #TYPE_YAPI}、{@link #TYPE_OPENAPI} */
    private String sourceType;

    /** 服务地址，如 https://yapi.example.com；OpenAPI 来源可留空 */
    private String baseUrl;

    /** OpenAPI 文档地址，如 https://api.example.com/v3/api-docs（OpenAPI 来源必填） */
    private String specUrl;

    /** 鉴权头名称，如 Authorization / X-API-Key（可空，YApi 来源不用） */
    private String authHeader;

    /** YApi 项目 ID（YApi 专用，OpenAPI 为 null） */
    private Long projectId;

    /** AES-256 密文（YApi token / OpenAPI 鉴权值），永不输出到接口 */
    @JsonIgnore
    private String tokenCipher;

    /** 是否已配置凭证（仅列表展示用，不落库） */
    @TableField(exist = false)
    private String tokenMask;

    private String createdBy;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
