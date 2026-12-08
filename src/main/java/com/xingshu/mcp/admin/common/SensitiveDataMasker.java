package com.xingshu.mcp.admin.common;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.regex.Pattern;

/**
 * 审计敏感字段脱敏：key 命中 token/secret/password/credential/key 时值替换为 ***。
 */
public final class SensitiveDataMasker {

    private static final Pattern SENSITIVE_KEY =
            Pattern.compile("(?i).*(token|secret|password|credential|aes[-_]?key).*");

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private SensitiveDataMasker() {
    }

    /**
     * 任意对象 → 脱敏后的 JSON 字符串；序列化失败时退化为简化字符串。
     */
    public static String maskToJson(Object value) {
        if (value == null) {
            return null;
        }
        try {
            JsonNode node = MAPPER.valueToTree(value);
            maskNode(node);
            String json = MAPPER.writeValueAsString(node);
            // 控制审计摘要体积
            return json.length() > 4000 ? json.substring(0, 4000) + "..." : json;
        } catch (Exception e) {
            return "[unserializable]";
        }
    }

    private static void maskNode(JsonNode node) {
        if (node instanceof ObjectNode objectNode) {
            var fields = objectNode.fields();
            while (fields.hasNext()) {
                var entry = fields.next();
                if (SENSITIVE_KEY.matcher(entry.getKey()).matches()) {
                    objectNode.put(entry.getKey(), "***");
                } else {
                    maskNode(entry.getValue());
                }
            }
        } else if (node.isArray()) {
            node.forEach(SensitiveDataMasker::maskNode);
        }
    }
}
