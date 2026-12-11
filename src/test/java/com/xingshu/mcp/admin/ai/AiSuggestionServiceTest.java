package com.xingshu.mcp.admin.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xingshu.mcp.admin.ai.dto.AiModels.SceneStat;
import com.xingshu.mcp.admin.ai.dto.AiModels.SuggestionStats;
import com.xingshu.mcp.admin.ai.entity.AiSuggestion;
import com.xingshu.mcp.admin.ai.mapper.AiSuggestionMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 采纳率统计与摘要：只覆盖纯计算部分，DB 交互用 mock。
 */
class AiSuggestionServiceTest {

    private final AiSuggestionMapper mapper = mock(AiSuggestionMapper.class);
    private final AiSuggestionService service = new AiSuggestionService(mapper, new ObjectMapper());

    @Test
    void adoptionRateIsAppliedOverTotalAndSplitByScene() {
        when(mapper.selectList(any())).thenReturn(List.of(
                row("toolName", "applied"),
                row("toolName", "applied"),
                row("toolName", "pending"),
                row("paramDesc", "dismissed"),
                row("paramDesc", "applied"),
                row("paramDesc", "pending"),
                row("unknown-scene", "weird-status")));

        SuggestionStats stats = service.stats(30);

        assertThat(stats.available()).isTrue();
        assertThat(stats.total()).isEqualTo(6);
        assertThat(stats.applied()).isEqualTo(3);
        assertThat(stats.pending()).isEqualTo(2);
        assertThat(stats.dismissed()).isEqualTo(1);
        assertThat(stats.adoptionRate()).isEqualTo(0.5);
        assertThat(stats.byScene()).extracting(SceneStat::scene)
                .containsExactly("toolName", "paramDesc");
        assertThat(stats.byScene().get(0).adoptionRate()).isEqualTo(0.6667);
    }

    @Test
    void statsDegradeWhenStoreIsUnavailable() {
        when(mapper.selectList(any())).thenThrow(new IllegalStateException("table not found"));

        SuggestionStats stats = service.stats(7);

        assertThat(stats.available()).isFalse();
        assertThat(stats.total()).isZero();
        assertThat(stats.byScene()).isEmpty();
    }

    @Test
    void digestIsStableAndSceneScoped() {
        assertThat(service.digest("toolName", List.of("a", "b")))
                .isEqualTo(service.digest("toolName", List.of("a", "b")))
                .isNotEqualTo(service.digest("paramDesc", List.of("a", "b")))
                .hasSize(64);
    }

    private AiSuggestion row(String scene, String status) {
        AiSuggestion entity = new AiSuggestion();
        entity.setScene(scene);
        entity.setStatus(status);
        return entity;
    }
}
