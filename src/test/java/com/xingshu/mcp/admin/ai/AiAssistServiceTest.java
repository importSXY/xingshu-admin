package com.xingshu.mcp.admin.ai;

import com.xingshu.mcp.admin.ai.dto.AiModels.DupPair;
import com.xingshu.mcp.admin.ai.dto.AiModels.DupTool;
import com.xingshu.mcp.admin.ai.dto.AiModels.NameInput;
import com.xingshu.mcp.admin.ai.dto.AiModels.NameRequest;
import com.xingshu.mcp.admin.ai.dto.AiModels.NameResponse;
import com.xingshu.mcp.admin.ai.dto.AiModels.NameSuggestion;
import com.xingshu.mcp.admin.ai.dto.AiModels.ParamInput;
import com.xingshu.mcp.admin.ai.dto.AiModels.ParamRequest;
import com.xingshu.mcp.admin.ai.dto.AiModels.ParamResponse;
import com.xingshu.mcp.admin.ai.dto.AiModels.ParamSuggestion;
import com.xingshu.mcp.admin.ai.dto.AiModels.TemplateRepair;
import com.xingshu.mcp.admin.ai.dto.AiModels.TemplateRepairRequest;
import com.xingshu.mcp.admin.ai.dto.AiModels.TemplateRepairResponse;
import com.xingshu.mcp.admin.ai.dto.AiModels.ToolDescRequest;
import com.xingshu.mcp.admin.ai.dto.AiModels.ToolDescResponse;
import com.xingshu.mcp.admin.ai.dto.AiModels.ToolDescSuggestion;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xingshu.mcp.admin.service.TemplateValidator;
import com.xingshu.mcp.admin.spi.AiAssist;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * AI 建议的业务闸门：非法名丢弃、冲突加后缀、参数白名单、脱敏与场景开关。
 */
class AiAssistServiceTest {

    private final AiProperties properties = new AiProperties();

    {
        properties.setEnabled(true);
        properties.setBaseUrl("http://ai.local/v1");
        properties.setApiKey("k");
        properties.setModel("m");
        properties.setMaskEnabled(true);
    }

    @Test
    void normalizesAndRejectsIllegalToolNames() {
        AiAssistService service = service(raw(List.of(
                new NameSuggestion("1", "Query Order By ID!", "按 ID 查订单", 0.9, false),
                new NameSuggestion("2", "订单查询", "中文名", 0.8, false),
                new NameSuggestion("3", "a", "太短", 0.5, false))), properties);

        NameResponse response = service.suggestToolNames(request(List.of(
                tool("1"), tool("2"), tool("3")), List.of()));

        assertThat(response.available()).isTrue();
        assertThat(response.suggestions()).singleElement()
                .satisfies(s -> assertThat(s.name()).isEqualTo("query_order_by_id"));
        assertThat(response.failedKeys()).containsExactlyInAnyOrder("2", "3");
    }

    @Test
    void dedupesAgainstExistingAndWithinBatch() {
        AiAssistService service = service(raw(List.of(
                new NameSuggestion("1", "query_order", "", 0.9, false),
                new NameSuggestion("2", "query_order", "", 0.9, false))), properties);

        NameResponse response = service.suggestToolNames(request(List.of(tool("1"), tool("2")),
                List.of("query_order")));

        assertThat(response.suggestions()).extracting(NameSuggestion::name)
                .containsExactly("query_order_2", "query_order_3");
        assertThat(response.suggestions()).allMatch(NameSuggestion::deduped);
    }

    @Test
    void masksBusinessIdsBeforeSendingOut() {
        AiAssistService service = service(raw(List.of()), properties);

        assertThat(service.maskPath("/api/v1/orders/123456/items/9f8e7d6c5b4a39281706"))
                .isEqualTo("/api/v1/orders/{id}/items/{id}");
        assertThat(service.maskPath("/api/v1/orders/550e8400-e29b-41d4-a716-446655440000"))
                .isEqualTo("/api/v1/orders/{id}");
    }

    @Test
    void paramDescriptionsDropUnknownNamesAndKeepPlaceholderOnlyByDefault() {
        AiAssistService service = service(new FakeAiAssist() {
            @Override
            public List<ParamSuggestion> fillParamDescriptions(String method, String path, String title,
                                                               List<ParamInput> params) {
                assertThat(params).extracting(ParamInput::name).containsExactly("orderId");
                return List.of(
                        new ParamSuggestion("orderId", "订单 ID，19 位数字", null, false),
                        new ParamSuggestion("invented", "模型凭空造的", null, false));
            }
        }, properties);

        ParamResponse response = service.fillParamDescriptions(new ParamRequest("GET", "/orders/1", "查订单",
                List.of(new ParamInput("orderId", "string", true, ""),
                        new ParamInput("note", "string", false, "人工写好的说明")),
                false));

        assertThat(response.descriptions()).singleElement()
                .satisfies(s -> assertThat(s.name()).isEqualTo("orderId"));
        assertThat(response.descriptions().get(0).placeholder()).isTrue();
        assertThat(response.failedNames()).isEmpty();
    }

    @Test
    void allScenesAreOpenOnceAiIsConfigured() {
        AiAssistService service = service(raw(List.of()), properties);

        assertThat(service.scenes())
                .containsExactlyInAnyOrder("toolName", "paramDesc", "templateRepair", "toolDesc", "dedup");
        assertThat(service.sceneEnabled("toolName")).isTrue();
        assertThat(service.sceneEnabled("paramDesc")).isTrue();
        assertThat(service.sceneEnabled("templateRepair")).isTrue();
        assertThat(service.sceneEnabled("toolDesc")).isTrue();
        assertThat(service.sceneEnabled("dedup")).isTrue();
        // 未知场景仍拒绝，避免拼错的名字被当成"已开启"
        assertThat(service.sceneEnabled("unknown")).isFalse();
    }

    @Test
    void generatesToolDescriptionAndTrimsNoise() {
        String longWhat = "创建" + "自定义组织".repeat(40);
        AiAssistService service = service(new FakeAiAssist() {
            @Override
            public ToolDescSuggestion suggestToolDescription(String method, String path, String title,
                                                             List<ParamInput> params) {
                assertThat(method).isEqualTo("POST");
                assertThat(path).doesNotContain("12345");
                return new ToolDescSuggestion(" " + longWhat + "。 ",
                        "用户需要新增组织时，\n例如开户场景。",
                        "组织 ID 与创建时间。", null);
            }
        }, properties);

        ToolDescResponse response = service.suggestToolDescription(new ToolDescRequest(
                "POST", "/api/v1/organizations/12345", "创建组织",
                List.of(new ParamInput("name", "string", true, null))));

        assertThat(response.available()).isTrue();
        assertThat(response.suggestion()).isNotNull();
        assertThat(response.suggestion().audience())
                .hasSize(100)
                .doesNotEndWith("。");
        assertThat(response.suggestion().whenToUse()).isEqualTo("用户需要新增组织时， 例如开户场景");
        assertThat(response.suggestion().returns()).isEqualTo("组织 ID 与创建时间");
        // 空字段统一回空串，前端可以直接写回表单
        assertThat(response.suggestion().cautions()).isEmpty();
    }

    @Test
    void rejectsToolDescriptionWithoutWhat() {
        AiAssistService service = service(new FakeAiAssist() {
            @Override
            public ToolDescSuggestion suggestToolDescription(String method, String path, String title,
                                                             List<ParamInput> params) {
                return new ToolDescSuggestion("  ", "何时用", "返回什么", "");
            }
        }, properties);

        ToolDescResponse response = service.suggestToolDescription(
                new ToolDescRequest("GET", "/api/v1/orders", "查订单", List.of()));

        assertThat(response.available()).isTrue();
        assertThat(response.suggestion()).isNull();
        assertThat(response.reason()).contains("做什么");
    }

    @Test
    void requiresPathForToolDescription() {
        AiAssistService service = service(raw(List.of()), properties);

        ToolDescResponse response = service.suggestToolDescription(
                new ToolDescRequest("GET", " ", "查订单", List.of()));

        assertThat(response.available()).isFalse();
        assertThat(response.reason()).contains("路径");
    }

    @Test
    void templateRepairMustPassValidatorAndLoseErrorTemplate() {
        AiAssistService service = service(new FakeAiAssist() {
            @Override
            public TemplateRepair repairTemplate(Map<String, Object> requestTemplate,
                                                 Map<String, Object> inputSchema, List<String> errors) {
                return new TemplateRepair(true, Map.of(
                        "method", "GET",
                        "url", "{{ .args.orderId }}",
                        "argsToUrlParam", true,
                        "errorResponseTemplate", Map.of("k", "v")),
                        List.of("把路径占位改成参数引用", "补充互斥开关", "多余的第四条"));
            }
        }, properties);

        TemplateRepairResponse response = service.repairTemplate(new TemplateRepairRequest(
                Map.of("properties", Map.of("orderId", Map.of("type", "string"))),
                Map.of("method", "GET", "url", "{{ .args.missing }}"),
                List.of("模版引用的参数 'missing' 未在 inputSchema.properties 中定义")));

        assertThat(response.available()).isTrue();
        assertThat(response.reason()).isNull();
        assertThat(response.repair().requestTemplate())
                .containsEntry("url", "{{ .args.orderId }}")
                .doesNotContainKey("errorResponseTemplate");
        assertThat(response.repair().notes()).hasSize(3);
    }

    @Test
    void templateRepairIsDiscardedWhenStillInvalid() {
        AiAssistService service = service(new FakeAiAssist() {
            @Override
            public TemplateRepair repairTemplate(Map<String, Object> requestTemplate,
                                                 Map<String, Object> inputSchema, List<String> errors) {
                // 模型没修好：引用了 schema 里不存在的参数
                return new TemplateRepair(true, Map.of("url", "{{ .args.nope }}"), List.of("修了"));
            }
        }, properties);

        TemplateRepairResponse response = service.repairTemplate(new TemplateRepairRequest(
                Map.of("properties", Map.of("orderId", Map.of("type", "string"))),
                Map.of("url", "{{ .args.missing }}"),
                List.of("参数 missing 未定义")));

        assertThat(response.available()).isTrue();
        assertThat(response.repair()).isNull();
        assertThat(response.reason()).contains("未通过校验");
    }

    @Test
    void templateRepairRestoresMaskedHost() {
        AiAssistService service = service(new FakeAiAssist() {
            @Override
            public TemplateRepair repairTemplate(Map<String, Object> requestTemplate,
                                                 Map<String, Object> inputSchema, List<String> errors) {
                // 发给模型的 host 必须是占位符
                assertThat(String.valueOf(requestTemplate.get("url"))).startsWith("{baseUrl}/orders");
                return new TemplateRepair(true, Map.of("url", "{baseUrl}/orders/{{ .args.orderId }}"),
                        List.of("改用参数引用"));
            }
        }, properties);

        TemplateRepairResponse response = service.repairTemplate(new TemplateRepairRequest(
                Map.of("properties", Map.of("orderId", Map.of("type", "string"))),
                Map.of("url", "http://inner.corp:8080/orders/{{ .args.id }}"),
                List.of("参数 id 未定义")));

        assertThat(response.repair()).isNotNull();
        assertThat(response.repair().requestTemplate().get("url"))
                .isEqualTo("http://inner.corp:8080/orders/{{ .args.orderId }}");
    }

    private AiAssistService service(AiAssist ai, AiProperties props) {
        // 留存服务在单测里用 mock：digest 返回 null 即「不落库、不复用」，正好覆盖降级路径
        return new AiAssistService(ai, props, mock(AiSuggestionService.class),
                new TemplateValidator(), new ObjectMapper());
    }

    private AiAssist raw(List<NameSuggestion> suggestions) {
        return new FakeAiAssist() {
            @Override
            public List<NameSuggestion> suggestToolNames(List<NameInput> tools) {
                return suggestions;
            }
        };
    }

    private NameRequest request(List<NameInput> tools, List<String> existing) {
        return new NameRequest("svc", existing, tools);
    }

    private NameInput tool(String key) {
        return new NameInput(key, "GET", "/api/v1/orders/{id}", "查订单", List.of("id"));
    }

    private static class FakeAiAssist implements AiAssist {
        @Override
        public String id() {
            return "fake";
        }

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public String unavailableReason() {
            return null;
        }

        @Override
        public List<NameSuggestion> suggestToolNames(List<NameInput> tools) {
            return List.of();
        }

        @Override
        public List<ParamSuggestion> fillParamDescriptions(String method, String path, String title,
                                                           List<ParamInput> params) {
            return List.of();
        }

        @Override
        public TemplateRepair repairTemplate(Map<String, Object> requestTemplate,
                                             Map<String, Object> inputSchema, List<String> errors) {
            return null;
        }

        @Override
        public ToolDescSuggestion suggestToolDescription(String method, String path, String title,
                                                         List<ParamInput> params) {
            return null;
        }

        @Override
        public List<DupPair> detectDuplicates(List<DupTool> existingTools, List<DupTool> draftTools,
                                              String serviceName) {
            return List.of();
        }
    }
}
