package com.xingshu.mcp.admin.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/**
 * 工具名约束契约：合法字符集、保留分隔串拒绝、运行时注册名拼接。
 */
class ToolNameValidatorTest {

    @Test
    void acceptsValidNames() {
        assertThatCode(() -> ToolNameValidator.validate("order_query")).doesNotThrowAnyException();
        assertThatCode(() -> ToolNameValidator.validate("user-Info_2")).doesNotThrowAnyException();
    }

    @Test
    void rejectsBlank() {
        assertThatThrownBy(() -> ToolNameValidator.validate(" "))
                .isInstanceOf(BizException.class);
    }

    @Test
    void rejectsIllegalCharacters() {
        assertThatThrownBy(() -> ToolNameValidator.validate("order.query"))
                .isInstanceOf(BizException.class);
    }

    @Test
    void rejectsReservedSeparator() {
        assertThatThrownBy(() -> ToolNameValidator.validate("a_tools_b"))
                .isInstanceOf(BizException.class);
    }

    @Test
    void buildsRuntimeName() {
        assertThat(ToolNameValidator.runtimeName("order-service", "create"))
                .isEqualTo("order-service_tools_create");
    }
}
