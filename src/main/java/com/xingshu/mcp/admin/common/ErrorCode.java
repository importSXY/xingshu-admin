package com.xingshu.mcp.admin.common;

import lombok.Getter;

/**
 * 错误码段约定（03 篇 §8）：
 * 1xxx 认证/权限；2xxx Nacos 交互；3xxx 接口文档来源（YApi / OpenAPI）；4xxx 校验；5xxx 网关实例；
 * 6xxx AI 辅助；9999 系统兜底。
 */
@Getter
public enum ErrorCode {

    // ---- 1xxx 认证 / 权限 ----
    UNAUTHORIZED(1001, "未登录或会话已过期"),
    FORBIDDEN(1003, "无权限执行该操作"),
    USER_DISABLED(1005, "账号已被禁用"),
    LOGIN_FAILED(1006, "用户名或密码错误"),
    AUTH_MODE_UNSUPPORTED(1007, "当前认证模式不支持该操作"),
    PASSWORD_MISMATCH(1008, "原密码不正确"),
    AUTH_PROVIDER_NOT_FOUND(1009, "身份源不存在或未启用"),
    AUTH_EXTERNAL_LOGIN_FAILED(1010, "外部账号认证失败"),
    AUTH_STATE_INVALID(1011, "SSO 会话状态无效或已过期，请重新发起登录"),
    AUTH_TICKET_INVALID(1012, "登录凭证无效或已过期，请重新登录"),
    AUTH_DOMAIN_NOT_ALLOWED(1013, "邮箱域名不在允许范围内"),
    AUTH_PROVISION_DISABLED(1014, "账号未开通，请联系管理员"),
    AUTH_PROVIDER_TEST_FAILED(1015, "身份源连接测试失败"),
    AUTH_PROVIDER_DUPLICATE(1016, "身份源标识已存在"),

    // ---- 2xxx Nacos 交互 ----
    NACOS_ERROR(2000, "Nacos 交互失败"),
    NACOS_AUTH_ERROR(2001, "Nacos 控制台鉴权失败"),
    NACOS_NOT_FOUND(2002, "Nacos 中不存在目标 MCP 服务"),
    NACOS_TIMEOUT(2003, "Nacos 请求超时"),
    SERVICE_LIST_PUBLISH_ERROR(2010, "服务清单配置发布失败"),
    AUTHZ_PUBLISH_ERROR(2011, "鉴权快照配置发布失败"),
    MCP_REGISTRY_UNAVAILABLE(2020, "MCP 注册中心未配置"),

    // ---- 3xxx 接口文档来源 ----
    API_DOC_ERROR(3000, "接口文档来源交互失败"),
    API_DOC_AUTH_ERROR(3001, "来源凭证失效或权限不足"),
    API_DOC_SOURCE_NOT_FOUND(3002, "接口来源配置不存在"),
    API_DOC_SOURCE_UNAVAILABLE(3010, "API 文档源未配置"),

    // ---- 4xxx 校验 ----
    VALIDATION_ERROR(4000, "参数校验失败"),
    TEMPLATE_INVALID(4001, "协议转化模版校验失败"),
    TOOL_NAME_INVALID(4002, "工具名不合法"),
    DRAFT_STATE_INVALID(4003, "草稿状态不允许该操作"),
    TENANT_NOT_FOUND(4010, "租户不存在"),
    API_KEY_NOT_FOUND(4011, "API Key 不存在"),
    TENANT_IN_USE(4012, "租户下仍有密钥，无法删除"),
    CALL_LOG_NOT_FOUND(4013, "调用记录不存在"),

    // ---- 5xxx 网关实例 ----
    GATEWAY_ERROR(5000, "网关实例交互失败"),
    GATEWAY_INSTANCE_NOT_FOUND(5001, "网关实例不存在"),
    GATEWAY_UNREACHABLE(5002, "网关实例不可达"),
    DEBUG_SESSION_ERROR(5010, "调试会话建立失败"),

    // ---- 6xxx AI 辅助 ----
    AI_UNAVAILABLE(6000, "AI 辅助未启用"),
    AI_CALL_FAILED(6001, "AI 调用失败"),
    AI_TIMEOUT(6002, "AI 调用超时"),

    // ---- 系统 ----
    SYSTEM_ERROR(9999, "系统内部错误");

    private final int code;
    private final String defaultMessage;

    ErrorCode(int code, String defaultMessage) {
        this.code = code;
        this.defaultMessage = defaultMessage;
    }
}
