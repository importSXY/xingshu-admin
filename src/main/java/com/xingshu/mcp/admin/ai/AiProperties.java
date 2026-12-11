package com.xingshu.mcp.admin.ai;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * AI 辅助配置（xingshu.ai.*）。
 *
 * <p>默认关闭：{@code enabled=false} 时装配 {@link NoopAiAssist}，所有 AI 入口在页面上不出现，
 * 平台行为与未接入 AI 完全一致。密钥只从环境变量读，不落库、不下发前端。</p>
 */
@Data
@Component
@ConfigurationProperties(prefix = "xingshu.ai")
public class AiProperties {

    /** 总开关；关闭时装配 Noop 实现。 */
    private boolean enabled = false;

    /** 实现标识，用于能力探测与排障。 */
    private String provider = "openai-compatible";

    /** 兼容 OpenAI 协议的地址，如 https://api.openai.com/v1，可指向内网/本地模型。 */
    private String baseUrl = "";

    /** API Key，仅从环境变量注入。 */
    private String apiKey = "";

    /** 模型名。 */
    private String model = "";

    /** 单次调用硬超时，不可无限等待。 */
    private int timeoutMs = 20000;

    /** 网络类失败的额外重试次数。 */
    private int maxRetries = 1;

    /** 是否对外发内容做脱敏（路径中的业务标识替换为 {id}）。 */
    private boolean maskEnabled = true;

    /** 配置是否完整（enabled 之外还需要地址、密钥、模型三者齐备）。 */
    public boolean configured() {
        return enabled && StringUtils.hasText(baseUrl) && StringUtils.hasText(apiKey)
                && StringUtils.hasText(model);
    }
}
