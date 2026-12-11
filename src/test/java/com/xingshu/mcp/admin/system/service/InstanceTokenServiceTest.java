package com.xingshu.mcp.admin.system.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.CryptoUtils;
import com.xingshu.mcp.admin.system.entity.GatewayInstance;
import com.xingshu.mcp.admin.system.mapper.GatewayInstanceMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

/**
 * 实例令牌契约：加密存取可往返、指纹只留末 4 位、入站校验接受任一实例令牌且无令牌时 fail-closed。
 */
class InstanceTokenServiceTest {

    private final CryptoUtils crypto = new CryptoUtils("test-aes-key");
    private final GatewayInstanceMapper mapper = mock(GatewayInstanceMapper.class);
    private final InstanceTokenService service = new InstanceTokenService(mapper, crypto);

    @Test
    void tokenRoundTripThroughCipherColumn() {
        GatewayInstance instance = new GatewayInstance();
        instance.setInternalTokenCipher(service.encrypt("gateway-token-aaaa1111"));

        assertThat(service.tokenOf(instance)).isEqualTo("gateway-token-aaaa1111");
    }

    @Test
    void hintKeepsOnlyLastFourChars() {
        assertThat(service.hint("gateway-token-aaaa1111")).isEqualTo("1111");
        assertThat(service.hint("abc")).isEqualTo("abc");
    }

    @Test
    void requirePlainRejectsBlankAndShortTokens() {
        assertThatThrownBy(() -> service.requirePlain("  ")).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> service.requirePlain("short")).isInstanceOf(BizException.class);
        assertThat(service.requirePlain("  gateway-token-1  ")).isEqualTo("gateway-token-1");
    }

    @Test
    void matchesAcceptsAnyRegisteredGatewayToken() {
        when(mapper.selectList(any())).thenReturn(List.of(
                instance("gw-a", "token-aaaa-1111"),
                instance("gw-b", "token-bbbb-2222")));

        assertThat(service.matches("token-aaaa-1111")).isTrue();
        assertThat(service.matches("token-bbbb-2222")).isTrue();
        assertThat(service.matches("token-cccc-3333")).isFalse();
        assertThat(service.matches(null)).isFalse();
    }

    @Test
    void matchesIsFailClosedWhenNoTokenRegistered() {
        when(mapper.selectList(any())).thenReturn(List.of());

        assertThat(service.matches("anything")).isFalse();
    }

    private GatewayInstance instance(String name, String plainToken) {
        GatewayInstance instance = new GatewayInstance();
        instance.setName(name);
        instance.setInternalTokenCipher(service.encrypt(plainToken));
        instance.setInternalTokenHint(service.hint(plainToken));
        return instance;
    }
}
