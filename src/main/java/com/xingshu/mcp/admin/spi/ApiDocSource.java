package com.xingshu.mcp.admin.spi;

import com.fasterxml.jackson.databind.JsonNode;
import com.xingshu.mcp.admin.apidoc.entity.ApiDocSourceConfig;

import java.util.List;

/**
 * API 文档源扩展点（SPI）：提供「来源配置 → 分组 → 接口定义」的只读拉取能力，
 * 供接口导入向导生成 MCP 工具草稿。
 *
 * <p>内置实现：{@code YapiClient}（YApi OpenAPI v1）、
 * {@code OpenApiDocClient}（OpenAPI 3.x / Swagger 2.0，覆盖 Swagger、Knife4j、springdoc、
 * Apifox 导出等）。接入其它文档平台时，实现本接口并注册为 Bean 即可，
 * 由 {@code ApiDocSourceRegistry} 按 {@link com.xingshu.mcp.admin.apidoc.entity.ApiDocSourceConfig#getSourceType()}
 * 自动分发，导入与浏览逻辑无需改动。</p>
 *
 * <p>返回值统一为 YApi 风格的原始 JSON（{@link JsonNode}），实现方负责把自家响应
 * 转成这套最小结构（{@code _id / title / method / path / catid / req_*}），
 * 再由上层 {@code ApiDocToolMapper} 做工具草稿映射。</p>
 */
public interface ApiDocSource {

    /** 实现标识，如 yapi、openapi。 */
    String id();

    /** 负责的来源类型（对应 {@code api_doc_sources.source_type}）。 */
    String sourceType();

    /** 是否负责处理该来源类型，默认按 {@link #sourceType()} 比对。 */
    default boolean supports(String sourceType) {
        return sourceType() != null && sourceType().equalsIgnoreCase(sourceType);
    }

    /** 是否可用（默认可用，来源配置由界面维护，不再依赖部署方全局配置）。 */
    default boolean available() {
        return true;
    }

    /** 不可用原因（available() 为 true 时返回 null），直接用于前端提示。 */
    default String unavailableReason() {
        return null;
    }

    /**
     * 校验来源配置并返回来源侧标识：YApi 返回项目 ID，OpenAPI 返回文档标题。
     * 连通性不通、凭证无效时抛 {@code BizException}。
     */
    String verify(ApiDocSourceConfig source, String credentialPlain);

    /** 来源基本信息（连通性测试/展示）。 */
    JsonNode getSourceMeta(ApiDocSourceConfig source);

    /** 指定分组下的全量接口（实现须自行翻页/过滤）。 */
    List<JsonNode> listAllCatInterfaces(ApiDocSourceConfig source, long catId);

    /** 来源全量接口（实现须自行翻页）。 */
    List<JsonNode> listAllInterfaces(ApiDocSourceConfig source);

    /** 接口详情。 */
    JsonNode getInterface(ApiDocSourceConfig source, long interfaceId);

    /** 分组菜单。 */
    JsonNode getCatMenu(ApiDocSourceConfig source);
}
