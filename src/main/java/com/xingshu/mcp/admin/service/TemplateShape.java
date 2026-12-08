package com.xingshu.mcp.admin.service;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * json-go-template 结构转换。
 *
 * 网关（spring-ai-alibaba NacosMcpGatewayToolCallback）要求的落库结构为嵌套式：
 * templates["json-go-template"] = {
 *   "requestTemplate": { method, url, headers, body?, argsToUrlParam?, argsToJsonBody?, argsToFormBody? },
 *   "argsPosition":    { 参数名: query|path|header|body|cookie },   // 平铺映射，与 requestTemplate 同级
 *   "responseTemplate"?: {...},
 *   "errorResponseTemplate"?: {...}
 * }
 *
 * 而 admin 内部（工具编辑器、YApi 草稿）流转的是拍平结构：上述 requestTemplate 字段与
 * argsPosition/responseTemplate 平铺在同一层。写入 Nacos 前必须 wrap，读出展示时 flatten。
 */
public final class TemplateShape {

    private static final String REQUEST_TEMPLATE = "requestTemplate";
    private static final String ARGS_POSITION = "argsPosition";
    private static final String RESPONSE_TEMPLATE = "responseTemplate";
    private static final String ERROR_RESPONSE_TEMPLATE = "errorResponseTemplate";

    private TemplateShape() {
    }

    /**
     * 拍平结构 → 网关要求的嵌套结构。输入已是嵌套结构（含 requestTemplate 键）时原样返回。
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> wrap(Map<String, Object> flat) {
        if (flat == null) {
            return null;
        }
        if (flat.get(REQUEST_TEMPLATE) instanceof Map) {
            return flat;
        }
        Map<String, Object> requestTemplate = new LinkedHashMap<>(flat);
        Object argsPosition = requestTemplate.remove(ARGS_POSITION);
        Object responseTemplate = requestTemplate.remove(RESPONSE_TEMPLATE);
        Object errorResponseTemplate = requestTemplate.remove(ERROR_RESPONSE_TEMPLATE);
        Map<String, Object> wrapped = new LinkedHashMap<>();
        wrapped.put(REQUEST_TEMPLATE, requestTemplate);
        if (argsPosition != null) {
            wrapped.put(ARGS_POSITION, argsPosition);
        }
        if (responseTemplate != null) {
            wrapped.put(RESPONSE_TEMPLATE, responseTemplate);
        }
        if (errorResponseTemplate != null) {
            wrapped.put(ERROR_RESPONSE_TEMPLATE, errorResponseTemplate);
        }
        return wrapped;
    }

    /**
     * 嵌套结构 → 拍平结构（供工具编辑器/模版校验使用）。输入不是嵌套结构时原样返回，兼容历史数据。
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> flatten(Map<String, Object> wrapped) {
        if (wrapped == null) {
            return null;
        }
        if (!(wrapped.get(REQUEST_TEMPLATE) instanceof Map)) {
            return wrapped;
        }
        Map<String, Object> flat = new LinkedHashMap<>((Map<String, Object>) wrapped.get(REQUEST_TEMPLATE));
        if (wrapped.get(ARGS_POSITION) != null) {
            flat.put(ARGS_POSITION, wrapped.get(ARGS_POSITION));
        }
        if (wrapped.get(RESPONSE_TEMPLATE) != null) {
            flat.put(RESPONSE_TEMPLATE, wrapped.get(RESPONSE_TEMPLATE));
        }
        if (wrapped.get(ERROR_RESPONSE_TEMPLATE) != null) {
            flat.put(ERROR_RESPONSE_TEMPLATE, wrapped.get(ERROR_RESPONSE_TEMPLATE));
        }
        return flat;
    }
}
