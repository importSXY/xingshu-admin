package com.xingshu.mcp.admin.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.service.dto.ServiceModels.ToolDescriptionParts;
import org.junit.jupiter.api.Test;

/**
 * 描述拼装契约：四段短文本 → 一段可直接下发给模型的 description。
 * 拼装是纯函数，不依赖数据库，Mapper 传 null 即可。
 */
class ToolDescriptionServiceTest {

    private final ToolDescriptionService service = new ToolDescriptionService(null);

    @Test
    void returnsNullWhenAllBlank() {
        assertThat(service.compose(null)).isNull();
        assertThat(service.compose(new ToolDescriptionParts())).isNull();
    }

    @Test
    void composesAudienceOnly() {
        assertThat(service.compose(parts("查询订单详情", null, null, null)))
                .isEqualTo("查询订单详情。");
    }

    @Test
    void composesAllSegments() {
        assertThat(service.compose(parts("查询订单", "用户提供了订单号", "订单列表，含状态与金额", "需要订单查询权限")))
                .isEqualTo("查询订单。当用户提供了订单号时使用。返回订单列表，含状态与金额。注意：需要订单查询权限。");
    }

    @Test
    void doesNotDuplicateExistingPrefixAndSuffix() {
        assertThat(service.compose(parts("查询订单", "当用户提供订单号时使用", "返回订单列表", null)))
                .isEqualTo("查询订单。当用户提供订单号时使用。返回订单列表。");
    }

    @Test
    void doesNotStackTimeWordFromUserInput() {
        // 用户自己写了「的时候」，不能再叠一个「时使用」
        assertThat(service.compose(parts("查询员工信息", "用户提供了工号，需要查询员工信息的时候", "员工信息", null)))
                .isEqualTo("查询员工信息。当用户提供了工号，需要查询员工信息时使用。返回员工信息。");
        // 用户写了「…时」，只补「使用」
        assertThat(service.compose(parts("查询订单", "用户提供订单号时", null, null)))
                .isEqualTo("查询订单。当用户提供订单号时使用。");
        // 「情况下」同理
        assertThat(service.compose(parts("查询订单", "用户提供了订单号的情况下", null, null)))
                .isEqualTo("查询订单。当用户提供了订单号的情况下使用。");
    }

    @Test
    void keepsUserConditionalPrefix() {
        assertThat(service.compose(parts("查询订单", "如果用户只给了手机号", null, null)))
                .isEqualTo("查询订单。如果用户只给了手机号时使用。");
    }

    @Test
    void doesNotDuplicateCautionPrefix() {
        assertThat(service.compose(parts("查询订单", null, null, "注意：需要订单查询权限")))
                .isEqualTo("查询订单。注意：需要订单查询权限。");
    }

    @Test
    void stripsTrailingPunctuationBeforeJoining() {
        assertThat(service.compose(parts("查询订单；", "用户提供了订单号，", "订单列表.", null)))
                .isEqualTo("查询订单。当用户提供了订单号时使用。返回订单列表。");
    }

    @Test
    void collapsesWhitespace() {
        assertThat(service.compose(parts("查询\n订单   详情", null, null, null)))
                .isEqualTo("查询 订单 详情。");
    }

    @Test
    void rejectsMissingAudience() {
        assertThatThrownBy(() -> service.compose(parts(null, "用户提供了订单号", null, null)))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("做什么");
    }

    @Test
    void rejectsOverlongDescription() {
        ToolDescriptionParts overlong = parts("查".repeat(100), "用".repeat(200), "返".repeat(200), "注".repeat(200));
        assertThatThrownBy(() -> service.compose(overlong))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("超过上限");
    }

    private ToolDescriptionParts parts(String audience, String whenToUse, String returns, String cautions) {
        ToolDescriptionParts p = new ToolDescriptionParts();
        p.setAudience(audience);
        p.setWhenToUse(whenToUse);
        p.setReturns(returns);
        p.setCautions(cautions);
        return p;
    }
}
