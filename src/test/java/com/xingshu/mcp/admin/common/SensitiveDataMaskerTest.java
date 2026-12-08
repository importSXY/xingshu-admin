package com.xingshu.mcp.admin.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * 审计脱敏契约：敏感 key 值替换为 ***，非敏感保留，递归覆盖嵌套对象与数组。
 */
class SensitiveDataMaskerTest {

    @Test
    void masksTopLevelSensitiveKeysAndKeepsOthers() {
        Map<String, Object> input = Map.of(
                "username", "alice",
                "password", "p@ssw0rd",
                "apiToken", "abc123");

        String json = SensitiveDataMasker.maskToJson(input);

        assertThat(json).contains("\"password\":\"***\"");
        assertThat(json).contains("\"apiToken\":\"***\"");
        assertThat(json).contains("\"username\":\"alice\"");
        assertThat(json).doesNotContain("p@ssw0rd");
        assertThat(json).doesNotContain("abc123");
    }

    @Test
    void masksNestedObjectsAndArrays() {
        Map<String, Object> inner = Map.of("secret", "s3cret");
        Map<String, Object> input = Map.of("payload", List.of(inner));

        String json = SensitiveDataMasker.maskToJson(input);

        assertThat(json).contains("\"secret\":\"***\"");
        assertThat(json).doesNotContain("s3cret");
    }

    @Test
    void keyMatchIsCaseInsensitive() {
        Map<String, Object> input = Map.of("TOKEN", "abc");

        assertThat(SensitiveDataMasker.maskToJson(input)).contains("\"TOKEN\":\"***\"");
    }

    @Test
    void nullReturnsNull() {
        assertThat(SensitiveDataMasker.maskToJson(null)).isNull();
    }
}
