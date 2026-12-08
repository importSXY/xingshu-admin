package com.xingshu.mcp.admin.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/**
 * AES-256-GCM 凭证加解密契约：往返一致、UTF-8 保真、IV 随机、密文损坏即失败。
 */
class CryptoUtilsTest {

    private final CryptoUtils crypto = new CryptoUtils("dev-only-insecure-yapi-aes-key");

    @Test
    void encryptThenDecryptRoundTrip() {
        String cipher = crypto.encrypt("sk-1234567890abcdef");

        assertThat(crypto.decrypt(cipher)).isEqualTo("sk-1234567890abcdef");
    }

    @Test
    void roundTripPreservesUtf8() {
        String plain = "令牌token_中文-密钥";

        assertThat(crypto.decrypt(crypto.encrypt(plain))).isEqualTo(plain);
    }

    @Test
    void encryptProducesDistinctCiphertextForSamePlain() {
        // 每次随机 12 字节 IV，同一明文不应产生相同密文
        assertThat(crypto.encrypt("same-plain")).isNotEqualTo(crypto.encrypt("same-plain"));
    }

    @Test
    void decryptRejectsCorruptedCiphertext() {
        assertThatThrownBy(() -> crypto.decrypt("not-base64!!"))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("解密失败");
    }
}
