package com.xingshu.mcp.admin.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 查重结果解析：提示词要求 pairs，但模型常回 items 或裸数组，
 * 解析器必须三种都认，否则查重永远「没有重复」。
 */
class OpenAiCompatibleAiAssistTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void readsPairsAsPromptRequires() {
        JsonNode pairs = OpenAiCompatibleAiAssist.extractDupPairs("""
                {"pairs":[{"draft":"query_order_1","existing":"get_order_detail","reason":"同一查询","confidence":0.9}]}
                """, mapper);

        assertThat(pairs).hasSize(1);
        assertThat(pairs.get(0).path("draft").asText()).isEqualTo("query_order_1");
    }

    @Test
    void toleratesItemsKeyAndBareArray() {
        assertThat(OpenAiCompatibleAiAssist.extractDupPairs("{\"items\":[{\"draft\":\"a\"}]}", mapper))
                .hasSize(1);
        assertThat(OpenAiCompatibleAiAssist.extractDupPairs("[{\"draft\":\"a\"}]", mapper))
                .hasSize(1);
    }

    @Test
    void toleratesMarkdownFenceAndTrailingText() {
        JsonNode pairs = OpenAiCompatibleAiAssist.extractDupPairs(
                "```json\n{\"pairs\":[{\"draft\":\"a\"}]}\n```\n以上。", mapper);

        assertThat(pairs).hasSize(1);
    }

    @Test
    void emptyOrUnknownShapeMeansNoDuplicate() {
        assertThat(OpenAiCompatibleAiAssist.extractDupPairs("{\"pairs\":[]}", mapper)).isEmpty();
        assertThat(OpenAiCompatibleAiAssist.extractDupPairs("{\"result\":\"none\"}", mapper)).isEmpty();
    }

    @Test
    void nonJsonContentFailsLoudly() {
        assertThatThrownBy(() -> OpenAiCompatibleAiAssist.extractDupPairs("没有重复", mapper))
                .hasMessageContaining("JSON");
    }
}
