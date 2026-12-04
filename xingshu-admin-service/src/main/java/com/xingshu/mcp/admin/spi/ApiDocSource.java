package com.xingshu.mcp.admin.spi;

import com.fasterxml.jackson.databind.JsonNode;
import com.xingshu.mcp.admin.yapi.entity.YapiProject;

import java.util.List;

/**
 * API 文档源扩展点（SPI）：提供「项目 → 分组 → 接口定义」的只读拉取能力，
 * 供接口导入向导生成 MCP 工具草稿。
 *
 * <p>默认实现为 {@link com.xingshu.mcp.admin.yapi.YapiClient}（YApi OpenAPI）。
 * 接入 Swagger/OpenAPI、Apifox、自研文档平台时，实现本接口并注册为 Bean，
 * 导入与浏览逻辑无需改动。</p>
 *
 * <p>返回值统一为原始 JSON（{@link JsonNode}），由各自的实现负责把自家响应
 * 转成文档源无关的最小结构，再由上层做字段映射。</p>
 */
public interface ApiDocSource {

    /** 实现标识，如 yapi。 */
    String id();

    /** 是否已完成配置、可发起调用。 */
    boolean available();

    /** 不可用原因（available() 为 true 时返回 null），直接用于前端提示。 */
    String unavailableReason();

    /** 项目基本信息（连通性测试）。 */
    JsonNode getProject(YapiProject project);

    /** 指定分组下的全量接口（实现须自行翻页）。 */
    List<JsonNode> listAllCatInterfaces(YapiProject project, long catId);

    /** 项目全量接口（实现须自行翻页）。 */
    List<JsonNode> listAllInterfaces(YapiProject project);

    /** 接口详情。 */
    JsonNode getInterface(YapiProject project, long interfaceId);

    /** 分组菜单。 */
    JsonNode getCatMenu(YapiProject project);

    /** 用 token 反查项目标识，兼作添加项目时的连通性校验。 */
    long fetchProjectId(String baseUrl, String tokenPlain);
}
