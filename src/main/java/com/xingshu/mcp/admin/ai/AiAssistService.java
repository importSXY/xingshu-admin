package com.xingshu.mcp.admin.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xingshu.mcp.admin.ai.dto.AiModels.DupPair;
import com.xingshu.mcp.admin.ai.dto.AiModels.DupRequest;
import com.xingshu.mcp.admin.ai.dto.AiModels.DupResponse;
import com.xingshu.mcp.admin.ai.dto.AiModels.DupTool;
import com.xingshu.mcp.admin.ai.dto.AiModels.NameInput;
import com.xingshu.mcp.admin.ai.dto.AiModels.NameRequest;
import com.xingshu.mcp.admin.ai.dto.AiModels.NameResponse;
import com.xingshu.mcp.admin.ai.dto.AiModels.NameSuggestion;
import com.xingshu.mcp.admin.ai.dto.AiModels.ParamInput;
import com.xingshu.mcp.admin.ai.dto.AiModels.ParamRequest;
import com.xingshu.mcp.admin.ai.dto.AiModels.ParamResponse;
import com.xingshu.mcp.admin.ai.dto.AiModels.ParamSuggestion;
import com.xingshu.mcp.admin.ai.dto.AiModels.StoredDups;
import com.xingshu.mcp.admin.ai.dto.AiModels.StoredNames;
import com.xingshu.mcp.admin.ai.dto.AiModels.StoredParams;
import com.xingshu.mcp.admin.ai.dto.AiModels.TemplateRepair;
import com.xingshu.mcp.admin.ai.dto.AiModels.TemplateRepairRequest;
import com.xingshu.mcp.admin.ai.dto.AiModels.TemplateRepairResponse;
import com.xingshu.mcp.admin.ai.dto.AiModels.ToolDescRequest;
import com.xingshu.mcp.admin.ai.dto.AiModels.ToolDescResponse;
import com.xingshu.mcp.admin.ai.dto.AiModels.ToolDescSuggestion;
import com.xingshu.mcp.admin.ai.entity.AiSuggestion;
import com.xingshu.mcp.admin.common.ToolNameValidator;
import com.xingshu.mcp.admin.service.TemplateValidator;
import com.xingshu.mcp.admin.service.dto.TemplateValidateModels.ValidateResult;
import com.xingshu.mcp.admin.spi.AiAssist;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * AI 辅助的业务闸门：场景开关、脱敏、输出校验、去重、失败降级都在这里。
 *
 * <p>实现方（模型）只提供"建议"，能否落地由本类决定；任何 AI 异常都不应让主流程失败，
 * 因此对外统一返回带 {@code available/reason} 的结果对象。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiAssistService {

    /** 单次模型调用的条目上限：超过则分批，避免一次 prompt 过大导致超时。 */
    private static final int NAME_BATCH = 20;

    /** 工具名上限（与 MCP 注册名规范保持一致，留有余量）。 */
    private static final int MAX_NAME_LENGTH = 64;

    /** 参数描述上限，超出截断而不是丢弃。 */
    private static final int MAX_DESC_LENGTH = 100;

    /** 工具描述四段的长度上限，与前端输入框 maxlength 保持一致。 */
    private static final int MAX_WHAT_LENGTH = 100;
    private static final int MAX_WHEN_LENGTH = 200;
    private static final int MAX_RETURN_LENGTH = 200;
    private static final int MAX_CAUTION_LENGTH = 200;

    private static final String SCENE_TOOL_NAME = "toolName";
    private static final String SCENE_PARAM_DESC = "paramDesc";
    private static final String SCENE_TEMPLATE = "templateRepair";
    private static final String SCENE_TOOL_DESC = "toolDesc";
    private static final String SCENE_DUP = "dedup";

    /** 全部场景：配置了 AI 就全开，不做场景级灰度。 */
    private static final Set<String> SCENES = Set.of(SCENE_TOOL_NAME, SCENE_PARAM_DESC,
            SCENE_TEMPLATE, SCENE_TOOL_DESC, SCENE_DUP);

    /** 查重单次比对的工具条数上限：超出部分不比对，避免 prompt 过大超时。 */
    private static final int MAX_DUP_DRAFT = 40;
    private static final int MAX_DUP_EXISTING = 80;
    /** 一次最多返回多少对疑似重复，以及单条描述的截断长度。 */
    private static final int MAX_DUP_PAIRS = 20;
    private static final int MAX_DUP_DESC = 300;
    private static final int MAX_DUP_REASON = 60;

    /** 模型修复结果里不允许出现的字段（网关未消费，也避免建议里塞进响应模版）。 */
    private static final String FORBIDDEN_TEMPLATE_KEY = "errorResponseTemplate";

    private final AiAssist ai;
    private final AiProperties properties;
    private final AiSuggestionService suggestions;
    private final TemplateValidator templateValidator;
    private final ObjectMapper objectMapper;

    public boolean available() {
        return ai.available();
    }

    public String unavailableReason() {
        return ai.available() ? null : ai.unavailableReason();
    }

    public Set<String> scenes() {
        return ai.available() ? SCENES : Set.of();
    }

    /** 场景是否可用：AI 已配置即全开，未知场景仍然拒绝。 */
    public boolean sceneEnabled(String scene) {
        return ai.available() && scene != null
                && SCENES.stream().anyMatch(s -> s.equalsIgnoreCase(scene));
    }

    /* ---- 5.1 工具名 ---- */

    public NameResponse suggestToolNames(NameRequest request) {
        List<NameInput> tools = request == null || request.tools() == null ? List.of() : request.tools();
        List<String> keys = tools.stream().map(NameInput::key).toList();
        if (tools.isEmpty()) {
            return new NameResponse(ai.available(), unavailableReason(), List.of(), List.of(), null);
        }
        if (!sceneEnabled(SCENE_TOOL_NAME)) {
            return NameResponse.unavailable(sceneReason(SCENE_TOOL_NAME), keys);
        }

        String serviceName = request.serviceName();
        List<NameInput> masked = maskedInputs(tools);
        String digest = suggestions.digest(SCENE_TOOL_NAME, Map.of(
                "service", serviceName == null ? "" : serviceName,
                "tools", masked,
                "existing", normalizedNames(request.existingNames())));

        // 同一批输入且历史建议已被采纳时直接复现，不重复调用模型
        Optional<AiSuggestion> reused = suggestions.findReusable(SCENE_TOOL_NAME, digest);
        if (reused.isPresent()) {
            StoredNames stored = readJson(reused.get().getSuggestionJson(), StoredNames.class);
            if (stored != null) {
                log.debug("AI 工具名命中历史建议，直接复用: id={}", reused.get().getId());
                return new NameResponse(true, "复用已采纳的历史建议", stored.suggestions(),
                        stored.failedKeys(), reused.get().getId());
            }
        }

        Set<String> taken = new HashSet<>();
        if (request.existingNames() != null) {
            for (String name : request.existingNames()) {
                if (StringUtils.hasText(name)) {
                    taken.add(name.trim().toLowerCase(Locale.ROOT));
                }
            }
        }

        Map<String, NameSuggestion> raw = new LinkedHashMap<>();
        String error = null;
        for (int from = 0; from < masked.size(); from += NAME_BATCH) {
            List<NameInput> shard = masked.subList(from, Math.min(from + NAME_BATCH, masked.size()));
            try {
                for (NameSuggestion s : ai.suggestToolNames(shard)) {
                    raw.putIfAbsent(s.key(), s);
                }
            } catch (RuntimeException e) {
                error = error == null ? e.getMessage() : error;
                log.warn("AI 工具名建议失败（{} 条）: {}", shard.size(), e.getMessage());
            }
        }

        List<NameSuggestion> accepted = new ArrayList<>();
        List<String> failed = new ArrayList<>();
        for (NameInput tool : tools) {
            NameSuggestion suggestion = raw.get(tool.key());
            String normalized = suggestion == null ? null : normalizeName(suggestion.name());
            if (normalized == null) {
                failed.add(tool.key());
                continue;
            }
            boolean deduped = false;
            String unique = normalized;
            if (taken.contains(unique)) {
                unique = suffixName(normalized, taken);
                deduped = unique != null;
                if (unique == null) {
                    failed.add(tool.key());
                    continue;
                }
            }
            taken.add(unique);
            accepted.add(new NameSuggestion(tool.key(), unique,
                    suggestion.reason() == null ? "" : suggestion.reason(),
                    suggestion.confidence(), deduped));
        }
        Long suggestionId = suggestions.record(SCENE_TOOL_NAME, "service",
                serviceName, serviceName, "", digest,
                new StoredNames(accepted, failed), ai.id(), properties.getModel());
        return new NameResponse(true, error, accepted, failed, suggestionId);
    }

    /* ---- 5.2 参数描述 ---- */

    public ParamResponse fillParamDescriptions(ParamRequest request) {
        List<ParamInput> params = request == null || request.params() == null ? List.of() : request.params();
        if (params.isEmpty()) {
            return new ParamResponse(ai.available(), unavailableReason(), List.of(), List.of(), null);
        }
        if (!sceneEnabled(SCENE_PARAM_DESC)) {
            return ParamResponse.unavailable(sceneReason(SCENE_PARAM_DESC),
                    params.stream().map(ParamInput::name).toList());
        }

        // 非占位描述默认不动：AI 只补敷衍值，避免覆盖人工写好的说明
        List<ParamInput> targets = new ArrayList<>();
        for (ParamInput p : params) {
            if (request.overwriteExisting() || isPlaceholder(p.name(), p.description())) {
                targets.add(p);
            }
        }
        if (targets.isEmpty()) {
            return new ParamResponse(true, "参数描述均已有内容，未做覆盖", List.of(), List.of(), null);
        }

        String maskedPath = maskPath(request.path());
        String digest = suggestions.digest(SCENE_PARAM_DESC, Map.of(
                "method", request.method() == null ? "" : request.method(),
                "path", maskedPath == null ? "" : maskedPath,
                "title", request.title() == null ? "" : request.title(),
                "params", targets));
        Optional<AiSuggestion> reused = suggestions.findReusable(SCENE_PARAM_DESC, digest);
        if (reused.isPresent()) {
            StoredParams stored = readJson(reused.get().getSuggestionJson(), StoredParams.class);
            if (stored != null) {
                log.debug("AI 参数描述命中历史建议，直接复用: id={}", reused.get().getId());
                return new ParamResponse(true, "复用已采纳的历史建议", stored.descriptions(),
                        stored.failedNames(), reused.get().getId());
            }
        }

        Map<String, ParamInput> byName = new LinkedHashMap<>();
        targets.forEach(p -> byName.put(p.name(), p));
        List<ParamSuggestion> out = new ArrayList<>();
        String error = null;
        try {
            for (ParamSuggestion s : ai.fillParamDescriptions(request.method(),
                    maskPath(request.path()), request.title(), targets)) {
                ParamInput origin = byName.get(s.name());
                if (origin == null) {
                    // 白名单：模型凭空造的参数一律丢弃
                    continue;
                }
                String description = cleanDescription(s.description());
                if (!StringUtils.hasText(description)) {
                    continue;
                }
                out.add(new ParamSuggestion(origin.name(), description, origin.description(),
                        isPlaceholder(origin.name(), origin.description())));
            }
        } catch (RuntimeException e) {
            error = e.getMessage();
            log.warn("AI 参数描述失败 {} {}: {}", request.method(), request.path(), e.getMessage());
        }

        Set<String> filled = new LinkedHashSet<>();
        out.forEach(s -> filled.add(s.name()));
        List<String> failed = targets.stream().map(ParamInput::name)
                .filter(name -> !filled.contains(name)).toList();
        Long suggestionId = suggestions.record(SCENE_PARAM_DESC, "tool",
                request.method() + " " + (maskedPath == null ? "" : maskedPath), "", request.path(),
                digest, new StoredParams(out, failed), ai.id(), properties.getModel());
        return new ParamResponse(true, error, out, failed, suggestionId);
    }

    /* ---- 5.3 模版修复 ---- */

    public TemplateRepairResponse repairTemplate(TemplateRepairRequest request) {
        if (request == null || request.requestTemplate() == null) {
            return TemplateRepairResponse.unavailable("缺少 requestTemplate，无法修复");
        }
        if (!sceneEnabled(SCENE_TEMPLATE)) {
            return TemplateRepairResponse.unavailable(sceneReason(SCENE_TEMPLATE));
        }
        Map<String, Object> schema = request.inputSchema() == null ? Map.of() : request.inputSchema();
        List<String> errors = request.errors() == null ? List.of() : request.errors();
        if (errors.isEmpty()) {
            return new TemplateRepairResponse(true, "模版当前没有校验错误，无需修复", null, null);
        }

        Map<String, Object> original = request.requestTemplate();
        String host = hostOf(original.get("url"));
        Map<String, Object> outgoing = new LinkedHashMap<>(original);
        if (StringUtils.hasText(host)) {
            outgoing.put("url", String.valueOf(original.get("url")).replace(host, "{baseUrl}"));
        }
        String digest = suggestions.digest(SCENE_TEMPLATE, Map.of(
                "template", outgoing, "schema", schema, "errors", errors));
        Optional<AiSuggestion> reused = suggestions.findReusable(SCENE_TEMPLATE, digest);
        if (reused.isPresent()) {
            TemplateRepair stored = readJson(reused.get().getSuggestionJson(), TemplateRepair.class);
            if (stored != null) {
                return new TemplateRepairResponse(true, null, reused.get().getId(), restoreHost(stored, host));
            }
        }

        TemplateRepair repair;
        try {
            repair = ai.repairTemplate(outgoing, schema, errors);
        } catch (RuntimeException e) {
            log.warn("AI 模版修复失败: {}", e.getMessage());
            return new TemplateRepairResponse(true, e.getMessage(), null, null);
        }
        if (repair == null || repair.requestTemplate() == null) {
            return new TemplateRepairResponse(true, "AI 未给出修复结果，请手工调整", null, null);
        }

        Map<String, Object> repaired = new LinkedHashMap<>(repair.requestTemplate());
        repaired.remove(FORBIDDEN_TEMPLATE_KEY);
        // 修复结果必须重新过校验器，过不了就当作没有建议——绝不把不确定的模版推给用户
        ValidateResult check = templateValidator.validate(repaired, schema);
        if (!check.isValid()) {
            String first = check.getErrors().isEmpty() ? "未知错误" : check.getErrors().get(0);
            return new TemplateRepairResponse(true, "AI 修复未通过校验：" + first, null, null);
        }
        if (repaired.equals(original)) {
            return new TemplateRepairResponse(true, "AI 认为模版无需修改", null, null);
        }

        TemplateRepair normalized = restoreHost(
                new TemplateRepair(true, repaired, limitNotes(repair.notes())), host);
        Long suggestionId = suggestions.record(SCENE_TEMPLATE, "tool",
                maskPath(String.valueOf(original.get("url"))), "", "", digest, normalized,
                ai.id(), properties.getModel());
        return new TemplateRepairResponse(true, null, suggestionId, normalized);
    }

    /* ---- 5.4 工具描述生成 ---- */

    public ToolDescResponse suggestToolDescription(ToolDescRequest request) {
        if (request == null || !StringUtils.hasText(request.path())) {
            return ToolDescResponse.unavailable("缺少接口路径，无法生成描述");
        }
        if (!sceneEnabled(SCENE_TOOL_DESC)) {
            return ToolDescResponse.unavailable(sceneReason(SCENE_TOOL_DESC));
        }

        String method = request.method() == null ? "" : request.method();
        String maskedPath = maskPath(request.path());
        List<ParamInput> params = request.params() == null ? List.of() : request.params();
        String digest = suggestions.digest(SCENE_TOOL_DESC, Map.of(
                "method", method,
                "path", maskedPath == null ? "" : maskedPath,
                "title", request.title() == null ? "" : request.title(),
                "params", params));
        Optional<AiSuggestion> reused = suggestions.findReusable(SCENE_TOOL_DESC, digest);
        if (reused.isPresent()) {
            ToolDescSuggestion stored = readJson(reused.get().getSuggestionJson(), ToolDescSuggestion.class);
            if (stored != null) {
                log.debug("AI 工具描述命中历史建议，直接复用: id={}", reused.get().getId());
                return new ToolDescResponse(true, "复用已采纳的历史建议", stored, reused.get().getId());
            }
        }

        ToolDescSuggestion raw;
        try {
            raw = ai.suggestToolDescription(method, maskedPath, request.title(), params);
        } catch (RuntimeException e) {
            log.warn("AI 工具描述生成失败 {} {}: {}", method, request.path(), e.getMessage());
            return new ToolDescResponse(true, e.getMessage(), null, null);
        }
        ToolDescSuggestion cleaned = cleanDesc(raw);
        if (cleaned == null) {
            // 「做什么」是必填项，模型没给就只能让人来写，不拿半成品糊弄
            return new ToolDescResponse(true, "AI 未给出可用的「做什么」，请手工填写", null, null);
        }
        Long suggestionId = suggestions.record(SCENE_TOOL_DESC, "tool",
                maskedPath, "", "", digest, cleaned, ai.id(), properties.getModel());
        return new ToolDescResponse(true, null, cleaned, suggestionId);
    }

    /* ---- 5.5 工具语义查重 ---- */

    /**
     * 只输出「疑似重复」的配对，不自动改名或合并：判重本身有歧义，决定权留给发布者。
     * 模型给的名字一律回白名单过滤，避免拿臆造的名字去误导用户。
     */
    public DupResponse detectDuplicates(DupRequest request) {
        List<DupTool> drafts = request == null || request.draftTools() == null
                ? List.of() : request.draftTools();
        if (drafts.isEmpty()) {
            return new DupResponse(ai.available(),
                    ai.available() ? "没有待发布的工具，无需查重" : unavailableReason(),
                    List.of(), false, null);
        }
        if (!sceneEnabled(SCENE_DUP)) {
            return DupResponse.unavailable(sceneReason(SCENE_DUP));
        }

        List<DupTool> existing = request.existingTools() == null ? List.of() : request.existingTools();
        boolean truncated = drafts.size() > MAX_DUP_DRAFT || existing.size() > MAX_DUP_EXISTING;
        List<DupTool> draftSlice = prepareDupTools(drafts, MAX_DUP_DRAFT);
        List<DupTool> existingSlice = prepareDupTools(existing, MAX_DUP_EXISTING);
        String serviceName = request.serviceName() == null ? "" : request.serviceName();

        String digest = suggestions.digest(SCENE_DUP, Map.of(
                "service", serviceName, "existing", existingSlice, "draft", draftSlice));
        Optional<AiSuggestion> reused = suggestions.findReusable(SCENE_DUP, digest);
        if (reused.isPresent()) {
            StoredDups stored = readJson(reused.get().getSuggestionJson(), StoredDups.class);
            if (stored != null) {
                log.debug("AI 语义查重命中历史建议，直接复用: id={}", reused.get().getId());
                return new DupResponse(true, "复用已采纳的历史建议", stored.pairs(),
                        stored.truncated(), reused.get().getId());
            }
        }

        Set<String> draftNames = dupNames(draftSlice);
        Set<String> existingNames = dupNames(existingSlice);
        List<DupPair> raw;
        String error = null;
        try {
            raw = ai.detectDuplicates(existingSlice, draftSlice, serviceName);
        } catch (RuntimeException e) {
            error = e.getMessage();
            log.warn("AI 语义查重失败（{} 个草稿工具）: {}", draftSlice.size(), e.getMessage());
            raw = List.of();
        }

        List<DupPair> pairs = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (DupPair pair : raw) {
            if (pair == null || pairs.size() >= MAX_DUP_PAIRS) {
                continue;
            }
            String draftName = pair.draftName() == null ? "" : pair.draftName().trim();
            String other = pair.existingName() == null ? "" : pair.existingName().trim();
            if (!draftNames.contains(draftName)) {
                log.debug("查重结果里的草稿名不在本次输入中，丢弃: {}", draftName);
                continue;
            }
            if (draftName.equals(other)) {
                // 同名不在这里判：由发布时的冲突策略（跳过/覆盖）处理
                continue;
            }
            String scope;
            if (existingNames.contains(other)) {
                scope = "existing";
            } else if (draftNames.contains(other)) {
                scope = "draft";
            } else {
                // 模型凭空造的名字：整条丢弃，不猜它想指谁
                continue;
            }
            if (!seen.add(draftName + '|' + other)) {
                continue;
            }
            pairs.add(new DupPair(draftName, other, scope,
                    clampText(pair.reason(), MAX_DUP_REASON), pair.confidence()));
        }

        Long suggestionId = suggestions.record(SCENE_DUP, "service", serviceName, serviceName,
                "", digest, new StoredDups(pairs, truncated), ai.id(), properties.getModel());
        return new DupResponse(true, error, pairs, truncated, suggestionId);
    }

    /* ---- 内部 ---- */

    /** 去空名、折叠描述并截断：查重只看语义，长描述对模型是噪声。 */
    private static List<DupTool> prepareDupTools(List<DupTool> tools, int limit) {
        List<DupTool> out = new ArrayList<>();
        for (DupTool t : tools) {
            if (out.size() >= limit) {
                break;
            }
            if (t == null || !StringUtils.hasText(t.name())) {
                continue;
            }
            out.add(new DupTool(t.name().trim(), clampText(t.description(), MAX_DUP_DESC)));
        }
        return out;
    }

    private static Set<String> dupNames(List<DupTool> tools) {
        Set<String> names = new HashSet<>();
        tools.forEach(t -> names.add(t.name()));
        return names;
    }

    /** 复用的历史建议是旧 JSON，解析失败按未命中处理。 */
    private <T> T readJson(String json, Class<T> type) {
        if (!StringUtils.hasText(json)) {
            return null;
        }
        try {
            return objectMapper.readValue(json, type);
        } catch (Exception e) {
            log.debug("AI 历史建议解析失败，按未命中处理: {}", e.getMessage());
            return null;
        }
    }

    private static List<String> normalizedNames(List<String> names) {
        if (names == null) {
            return List.of();
        }
        return names.stream().filter(StringUtils::hasText)
                .map(n -> n.trim().toLowerCase(Locale.ROOT)).sorted().toList();
    }

    /** url 的 scheme + host + port，用于脱敏与回填；不是完整 URL 时返回空串。 */
    private static String hostOf(Object rawUrl) {
        String url = rawUrl instanceof String s ? s : null;
        if (!StringUtils.hasText(url)) {
            return "";
        }
        int scheme = url.indexOf("://");
        if (scheme < 0) {
            return "";
        }
        int slash = url.indexOf('/', scheme + 3);
        return slash < 0 ? url : url.substring(0, slash);
    }

    /** 发出去时 host 换成 {baseUrl}，模型回包再换回真 host，避免内网域名外发。 */
    private static TemplateRepair restoreHost(TemplateRepair repair, String host) {
        if (repair == null || !StringUtils.hasText(host) || repair.requestTemplate() == null) {
            return repair;
        }
        Map<String, Object> template = new LinkedHashMap<>(repair.requestTemplate());
        Object url = template.get("url");
        if (url instanceof String text && text.contains("{baseUrl}")) {
            template.put("url", text.replace("{baseUrl}", host));
        }
        return new TemplateRepair(repair.changed(), template, repair.notes());
    }

    private static List<String> limitNotes(List<String> notes) {
        if (notes == null) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String note : notes) {
            if (!StringUtils.hasText(note)) {
                continue;
            }
            if (out.size() >= 3) {
                break;
            }
            String text = note.trim();
            out.add(text.length() > 80 ? text.substring(0, 80) : text);
        }
        return out;
    }

    private String sceneReason(String scene) {
        if (!ai.available()) {
            return ai.unavailableReason();
        }
        return "不支持的 AI 场景：" + scene;
    }

    private List<NameInput> maskedInputs(List<NameInput> tools) {
        List<NameInput> out = new ArrayList<>(tools.size());
        for (NameInput t : tools) {
            out.add(new NameInput(t.key(), t.method(), maskPath(t.path()), t.title(), t.paramNames()));
        }
        return out;
    }

    /** 路径里的业务标识对模型没有价值，反而会把真实 ID 送出去。 */
    String maskPath(String path) {
        if (!StringUtils.hasText(path) || !properties.isMaskEnabled()) {
            return path;
        }
        return path
                .replaceAll("/[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}", "/{id}")
                .replaceAll("/[0-9a-fA-F]{16,}", "/{id}")
                .replaceAll("/\\d+", "/{id}");
    }

    /**
     * 模型输出可能带空格、大写、中文标点，先归一化再校验；不合规即丢弃，
     * 不做"猜一个能过的名字"这种事。
     */
    String normalizeName(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        String name = raw.trim().toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9_-]+", "_")
                .replaceAll("_+", "_")
                .replaceAll("^_|_$", "");
        if (name.length() < 3 || name.length() > MAX_NAME_LENGTH || name.contains("_tools_")) {
            return null;
        }
        try {
            ToolNameValidator.validate(name);
            return name;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** 冲突时追加 _2.._99；超长先截断主体，保证结果仍合法且不超长。 */
    private String suffixName(String base, Set<String> taken) {
        for (int i = 2; i <= 99; i++) {
            String suffix = "_" + i;
            String head = base.length() + suffix.length() > MAX_NAME_LENGTH
                    ? base.substring(0, MAX_NAME_LENGTH - suffix.length())
                    : base;
            String candidate = head + suffix;
            if (!taken.contains(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * 描述四段的清洗：折叠空白、去掉尾部标点（拼装时会统一补「。」）、按上限截断。
     * 「做什么」为空视为整条不可用——它是 MCP 工具描述的主句。
     */
    private ToolDescSuggestion cleanDesc(ToolDescSuggestion raw) {
        if (raw == null) {
            return null;
        }
        String what = clampText(raw.audience(), MAX_WHAT_LENGTH);
        if (!StringUtils.hasText(what)) {
            return null;
        }
        return new ToolDescSuggestion(what,
                clampText(raw.whenToUse(), MAX_WHEN_LENGTH),
                clampText(raw.returns(), MAX_RETURN_LENGTH),
                clampText(raw.cautions(), MAX_CAUTION_LENGTH));
    }

    /** 折叠空白、去尾部标点后截断；空值返回空串，不返回 null（便于前端直接写回）。 */
    static String clampText(String raw, int max) {
        if (!StringUtils.hasText(raw)) {
            return "";
        }
        String text = raw.trim().replaceAll("\\s+", " ").replaceAll("[。.；;，,、\\s]+$", "");
        return text.length() > max ? text.substring(0, max) : text;
    }

    String cleanDescription(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        String text = raw.trim().replaceAll("\\s+", " ");
        if (text.length() > MAX_DESC_LENGTH) {
            text = text.substring(0, MAX_DESC_LENGTH);
        }
        return text;
    }

    /** 与前端 placeholder 判定保持一致：空、同名、泛称都算"待补全"。 */
    static boolean isPlaceholder(String name, String description) {
        if (!StringUtils.hasText(description)) {
            return true;
        }
        String d = description.trim();
        return d.equalsIgnoreCase(name)
                || "参数".equals(d)
                || "路径参数".equals(d)
                || "查询参数".equals(d)
                || "请求体参数".equals(d)
                || "--".equals(d);
    }
}
