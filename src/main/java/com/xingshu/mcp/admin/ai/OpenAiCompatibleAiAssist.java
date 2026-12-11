package com.xingshu.mcp.admin.ai;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xingshu.mcp.admin.ai.dto.AiModels.DupPair;
import com.xingshu.mcp.admin.ai.dto.AiModels.DupTool;
import com.xingshu.mcp.admin.ai.dto.AiModels.NameInput;
import com.xingshu.mcp.admin.ai.dto.AiModels.NameSuggestion;
import com.xingshu.mcp.admin.ai.dto.AiModels.ParamInput;
import com.xingshu.mcp.admin.ai.dto.AiModels.ParamSuggestion;
import com.xingshu.mcp.admin.ai.dto.AiModels.TemplateRepair;
import com.xingshu.mcp.admin.ai.dto.AiModels.ToolDescSuggestion;
import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.ErrorCode;
import com.xingshu.mcp.admin.spi.AiAssist;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 阶段 0 的 AI 实现：任何兼容 OpenAI 协议的 {@code /chat/completions} 端点（公有云 / 内网 / 本地模型）。
 *
 * <p>只用 JDK HttpClient，不引新依赖。三条硬约束：</p>
 * <ul>
 *   <li>超时不可无限：{@code timeout-ms} 直接作用于单次请求；</li>
 *   <li>结果不做业务校验（合法性、白名单、去重都在 {@code AiAssistService}）；</li>
 *   <li>回包按 JSON 解析，容忍模型包了 markdown 代码块。</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "xingshu.ai", name = "enabled", havingValue = "true")
public class OpenAiCompatibleAiAssist implements AiAssist {

    private static final String NAME_SYSTEM_PROMPT = """
            你是 MCP 工具命名助手：为一批 HTTP 接口生成语义化工具名。
            规则：
            1. snake_case，只含小写字母、数字、下划线；以动词开头（query/create/update/delete/list/count 等）；
            2. 必须包含业务对象，避免 get_api_v1_xxx 这类无信息前缀；路径中的版本号、api 等噪声词请忽略；
            3. 长度 3-48，不得包含子串 "tools"；
            4. reason 为一句话中文依据（不超过 40 字）；confidence 为 0-1 之间的小数；
            5. 只输出 JSON：{"items":[{"key":"原样回传输入的 key","name":"工具名","reason":"依据","confidence":0.9}]}
            6. 不要输出 markdown 代码块，不要输出任何解释。
            """;

    private static final String PARAM_SYSTEM_PROMPT = """
            你是接口参数描述助手：为 HTTP 接口的参数补写简短中文描述。
            规则：
            1. 每条描述不超过 100 字，说明参数含义与取值格式，例如「订单 ID，19 位数字」；
            2. 只允许为输入里出现过的参数写描述，不得新增参数；
            3. 信息不足时描述格式与常见取值，不要编造业务字段含义；
            4. 只输出 JSON：{"items":[{"name":"参数名","description":"描述"}]}
            5. 不要输出 markdown 代码块，不要输出任何解释。
            """;

    private static final String TEMPLATE_SYSTEM_PROMPT = """
            你是 json-go-template 模版修复助手：给你 requestTemplate、inputSchema 与校验错误列表，只修模版本身。
            规则：
            1. 插值只允许 {{ .args.x }}（可带嵌套路径）、{{ .extendedData }}、{{ ${nacos.dataId/group}.key }}；
            2. 只能引用 inputSchema.properties 中已存在的参数名，不得新增参数、不得修改 schema；
            3. argsToJsonBody / argsToUrlParam / argsToFormBody 三者互斥，且不能与 body 模版同时存在；
            4. 不得输出 errorResponseTemplate 字段；
            5. 保持原 method / url 的业务语义，不要换接口用途；
            6. 只输出 JSON：{"requestTemplate":{...},"notes":["改动说明"],"changed":true}
            7. notes 为不超过 3 条中文短句；不要输出 markdown 代码块与任何解释。
            """;

    private static final String DESC_SYSTEM_PROMPT = """
            你是 MCP 工具描述助手：为 HTTP 接口写「工具描述」，供模型判断该不该调用。
            规则：
            1. audience（做什么）：一句话说明接口用途，不超过 100 字，不要写接口文档腔；
            2. whenToUse（何时用）：典型使用场景，不超过 200 字；不要自己写「当…时使用」，系统会自动补；
            3. returns（返回什么）：返回内容要点，不超过 200 字；不要以「返回」开头，系统会自动补；
            4. cautions（注意事项）：权限、限流、前置条件，没有就给空字符串，不要编造；
            5. 只依据给定的方法、路径、标题与参数名推断，信息不足时写得保守，不要臆造业务字段；
            6. 只输出 JSON：{"audience":"","whenToUse":"","returns":"","cautions":"","reason":"一句话依据"}
            7. 不要输出 markdown 代码块，不要输出任何解释。
            """;

    private static final String DUP_SYSTEM_PROMPT = """
            你是 MCP 工具查重助手：判断「本次要发布的工具」（draft）与「目标服务已有工具」（existing）之间，
            以及 draft 彼此之间，是否存在语义重复——同一件事的两种封装。
            规则：
            1. 只按语义判断：同一业务动作、同一资源同一目的才算重复；名字不同但做同一件事算重复，
               名字相似但用途不同（如「查询订单」与「取消订单」）不算；
            2. 你只能看到每个工具的 name 与 description，看不到参数 schema、请求体、返回值与分页方式；
               不要推断这些维度，也不要在理由里提及「仅参数不同」「入参不同」「返回不同」之类看不到的差异；
            3. 参数多少、分页与否、路径风格差异都不构成「不重复」的理由；
            4. 每条给出 draft（草稿工具名，原样回传）、existing（重复对象的工具名；与 draft 内部其它工具重复时填该工具名）、
               reason（一句话中文依据，只说明为什么判定为同一件事，不列举差异，不超过 40 字）、
               confidence（0-1 之间的小数）；
            5. 没有重复就返回空数组，不要为了凑数硬判；
            6. 只输出 JSON：{"pairs":[{"draft":"","existing":"","reason":"","confidence":0.9}]}
            7. 不要输出 markdown 代码块，不要输出任何解释。
            """;

    private final AiProperties properties;
    private final ObjectMapper objectMapper;

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    @Override
    public String id() {
        return StringUtils.hasText(properties.getProvider()) ? properties.getProvider() : "openai-compatible";
    }

    @Override
    public boolean available() {
        return properties.configured();
    }

    @Override
    public String unavailableReason() {
        if (!properties.isEnabled()) {
            return "未开启 AI 辅助（xingshu.ai.enabled=false）";
        }
        if (!StringUtils.hasText(properties.getBaseUrl())) {
            return "未配置 xingshu.ai.base-url（AI_BASE_URL）";
        }
        if (!StringUtils.hasText(properties.getApiKey())) {
            return "未配置 xingshu.ai.api-key（AI_API_KEY）";
        }
        if (!StringUtils.hasText(properties.getModel())) {
            return "未配置 xingshu.ai.model（AI_MODEL）";
        }
        return null;
    }

    @Override
    public List<NameSuggestion> suggestToolNames(List<NameInput> tools) {
        if (tools == null || tools.isEmpty()) {
            return List.of();
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("tools", tools);
        JsonNode items = parseItems(chat("toolName", NAME_SYSTEM_PROMPT, toJson(payload)));
        List<NameSuggestion> out = new ArrayList<>();
        for (JsonNode item : items) {
            String key = item.path("key").asText("");
            String name = item.path("name").asText("");
            if (key.isBlank() || name.isBlank()) {
                continue;
            }
            out.add(new NameSuggestion(key, name,
                    item.path("reason").asText(""),
                    item.hasNonNull("confidence") ? item.path("confidence").asDouble() : null,
                    false));
        }
        return out;
    }

    @Override
    public List<ParamSuggestion> fillParamDescriptions(String method, String path, String title,
                                                       List<ParamInput> params) {
        if (params == null || params.isEmpty()) {
            return List.of();
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("method", method);
        payload.put("path", path);
        payload.put("title", title);
        payload.put("params", params);
        JsonNode items = parseItems(chat("paramDesc", PARAM_SYSTEM_PROMPT, toJson(payload)));
        List<ParamSuggestion> out = new ArrayList<>();
        for (JsonNode item : items) {
            String name = item.path("name").asText("");
            String description = item.path("description").asText("");
            if (name.isBlank() || description.isBlank()) {
                continue;
            }
            out.add(new ParamSuggestion(name, description, null, false));
        }
        return out;
    }

    @Override
    public TemplateRepair repairTemplate(Map<String, Object> requestTemplate,
                                         Map<String, Object> inputSchema,
                                         List<String> errors) {
        if (requestTemplate == null || requestTemplate.isEmpty()) {
            return null;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("requestTemplate", requestTemplate);
        payload.put("inputSchema", inputSchema == null ? Map.of() : inputSchema);
        payload.put("errors", errors == null ? List.of() : errors);
        JsonNode root = parseJson(chat("templateRepair", TEMPLATE_SYSTEM_PROMPT, toJson(payload)));
        JsonNode template = root.path("requestTemplate");
        if (!template.isObject()) {
            return null;
        }
        Map<String, Object> repaired = objectMapper.convertValue(template,
                new TypeReference<Map<String, Object>>() {
                });
        List<String> notes = new ArrayList<>();
        for (JsonNode note : root.path("notes")) {
            if (notes.size() >= 3) {
                break;
            }
            String text = note.asText("");
            if (!text.isBlank()) {
                notes.add(text.length() > 80 ? text.substring(0, 80) : text);
            }
        }
        return new TemplateRepair(root.path("changed").asBoolean(true), repaired, notes);
    }

    @Override
    public ToolDescSuggestion suggestToolDescription(String method, String path, String title,
                                                     List<ParamInput> params) {
        if (!StringUtils.hasText(path)) {
            return null;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("method", method);
        payload.put("path", path);
        payload.put("title", title);
        payload.put("params", params == null ? List.of() : params);
        JsonNode root = parseJson(chat("toolDesc", DESC_SYSTEM_PROMPT, toJson(payload)));
        return new ToolDescSuggestion(
                root.path("audience").asText(""),
                root.path("whenToUse").asText(""),
                root.path("returns").asText(""),
                root.path("cautions").asText(""));
    }

    @Override
    public List<DupPair> detectDuplicates(List<DupTool> existingTools, List<DupTool> draftTools,
                                          String serviceName) {
        if (draftTools == null || draftTools.isEmpty()) {
            return List.of();
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("serviceName", serviceName);
        payload.put("existing", existingTools == null ? List.of() : existingTools);
        payload.put("draft", draftTools);
        JsonNode items = parseDupPairs(chat("dedup", DUP_SYSTEM_PROMPT, toJson(payload)));
        log.debug("AI 查重返回 {} 对候选（draft={}, existing={}）", items.size(),
                draftTools.size(), existingTools == null ? 0 : existingTools.size());
        List<DupPair> out = new ArrayList<>();
        for (JsonNode item : items) {
            String draft = item.path("draft").asText("");
            String existing = item.path("existing").asText("");
            if (draft.isBlank()) {
                continue;
            }
            out.add(new DupPair(draft, existing, "",
                    item.path("reason").asText(""),
                    item.hasNonNull("confidence") ? item.path("confidence").asDouble() : null));
        }
        return out;
    }

    /* ---- HTTP / 解析 ---- */

    private String chat(String scene, String systemPrompt, String userPayload) {
        if (!available()) {
            throw new BizException(ErrorCode.AI_UNAVAILABLE, unavailableReason());
        }
        long start = System.nanoTime();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", properties.getModel());
        body.put("temperature", 0.2);
        body.put("messages", List.of(
                Map.of("role", "system", "content", systemPrompt),
                Map.of("role", "user", "content", userPayload)));
        String requestBody = toJson(body);

        int attempts = Math.max(0, properties.getMaxRetries()) + 1;
        Exception last = null;
        for (int i = 0; i < attempts; i++) {
            try {
                return send(requestBody, scene, start);
            } catch (BizException e) {
                // 配置类与 4xx 不重试：重试只会把同一份错误再打一遍
                throw e;
            } catch (Exception e) {
                last = e;
                log.warn("AI 调用第 {} 次失败（scene={}）: {}", i + 1, scene, e.getMessage());
            }
        }
        long elapsed = (System.nanoTime() - start) / 1_000_000;
        log.warn("AI 调用最终失败 scene={} elapsed={}ms", scene, elapsed);
        if (last instanceof HttpTimeoutException) {
            throw new BizException(ErrorCode.AI_TIMEOUT,
                    "AI 调用超时（" + properties.getTimeoutMs() + "ms），已跳过本次建议");
        }
        throw new BizException(ErrorCode.AI_CALL_FAILED,
                "AI 调用失败：" + (last == null ? "未知原因" : last.getMessage()));
    }

    private String send(String requestBody, String scene, long start) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint()))
                .timeout(Duration.ofMillis(Math.max(1000, properties.getTimeoutMs())))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + properties.getApiKey())
                .POST(HttpRequest.BodyPublishers.ofString(requestBody, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        int status = response.statusCode();
        if (status / 100 != 2) {
            String brief = brief(response.body());
            log.warn("AI 服务返回 {}（scene={}）: {}", status, scene, brief);
            if (status >= 500) {
                // 5xx 交给外层重试
                throw new IOException("HTTP " + status + "：" + brief);
            }
            throw new BizException(ErrorCode.AI_CALL_FAILED, "AI 服务返回 " + status + "：" + brief);
        }
        JsonNode root = objectMapper.readTree(response.body());
        String content = root.path("choices").path(0).path("message").path("content").asText("");
        if (content.isBlank()) {
            throw new BizException(ErrorCode.AI_CALL_FAILED, "AI 返回内容为空");
        }
        JsonNode usage = root.path("usage");
        log.info("AI 调用完成 scene={} model={} elapsed={}ms promptTokens={} completionTokens={}",
                scene, properties.getModel(), (System.nanoTime() - start) / 1_000_000,
                usage.path("prompt_tokens").asInt(-1), usage.path("completion_tokens").asInt(-1));
        return content;
    }

    /** 只取第一个 JSON 对象，容忍 ```json 包裹与前后解释文字。 */
    private JsonNode parseJson(String content) {
        String text = content.trim();
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) {
            throw new BizException(ErrorCode.AI_CALL_FAILED, "AI 返回的不是 JSON 对象");
        }
        try {
            return objectMapper.readTree(text.substring(start, end + 1));
        } catch (IOException e) {
            throw new BizException(ErrorCode.AI_CALL_FAILED, "AI 返回的 JSON 无法解析");
        }
    }

    private JsonNode parseItems(String content) {
        JsonNode items = parseJson(content).path("items");
        return items.isArray() ? items : objectMapper.createArrayNode();
    }

    private JsonNode parseDupPairs(String content) {
        return extractDupPairs(content, objectMapper);
    }

    /**
     * 查重结果解析：提示词要求 {"pairs":[...]}，但不同模型会惯性输出 {"items":[...]} 或裸数组，
     * 三种形态都认。只取数组那一层，认不出就当无重复，不猜。
     */
    static JsonNode extractDupPairs(String content, ObjectMapper mapper) {
        String text = content == null ? "" : content.trim();
        if (text.startsWith("[")) {
            int end = text.lastIndexOf(']');
            if (end > 0) {
                try {
                    JsonNode arr = mapper.readTree(text.substring(0, end + 1));
                    if (arr.isArray()) {
                        return arr;
                    }
                } catch (IOException e) {
                    log.debug("查重返回的数组解析失败: {}", e.getMessage());
                }
            }
        }
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) {
            throw new BizException(ErrorCode.AI_CALL_FAILED, "AI 返回的不是 JSON 对象");
        }
        JsonNode root;
        try {
            root = mapper.readTree(text.substring(start, end + 1));
        } catch (IOException e) {
            throw new BizException(ErrorCode.AI_CALL_FAILED, "AI 返回的 JSON 无法解析");
        }
        for (String key : List.of("pairs", "items")) {
            JsonNode arr = root.path(key);
            if (arr.isArray()) {
                return arr;
            }
        }
        log.warn("查重返回里没有 pairs/items 数组，按无重复处理: {}",
                text.length() <= 200 ? text : text.substring(0, 200) + "…");
        return mapper.createArrayNode();
    }

    private String endpoint() {
        String base = properties.getBaseUrl().trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base.endsWith("/chat/completions") ? base : base + "/chat/completions";
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (IOException e) {
            throw new BizException(ErrorCode.AI_CALL_FAILED, "构造 AI 请求失败");
        }
    }

    private String brief(String body) {
        if (body == null) {
            return "";
        }
        String text = body.replaceAll("\\s+", " ").trim();
        return text.length() <= 200 ? text : text.substring(0, 200) + "…";
    }
}
