package com.xingshu.mcp.admin.system.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.CryptoUtils;
import com.xingshu.mcp.admin.common.ErrorCode;
import com.xingshu.mcp.admin.system.entity.GatewayInstance;
import com.xingshu.mcp.admin.system.mapper.GatewayInstanceMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

/**
 * 网关实例内部令牌：加密存取 + 反向校验集合。
 *
 * <p>令牌由各网关在自身配置文件里自定义，管理端只保存对应关系，因此容器内存在多把互不相同的令牌：
 * <ul>
 *   <li>出站（admin → gateway）：按实例解密自己的令牌放在 {@code X-Internal-Token}；</li>
 *   <li>入站（gateway → admin）：请求头只有令牌本身，无法知道来源实例，
 *       故用「全库令牌指纹集合」做常数复杂度比对，任一命中即放行。</li>
 * </ul>
 * 集合只缓存 SHA-256 指纹，不缓存明文；写操作主动失效，TTL 仅兜底多副本部署。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InstanceTokenService {

    /** 指纹集合缓存有效期；单机部署时写操作会立即失效，多副本依赖这个兜底 */
    private static final long CACHE_TTL_MS = 30_000L;

    private static final int MIN_TOKEN_LENGTH = 8;

    private final GatewayInstanceMapper instanceMapper;
    private final CryptoUtils cryptoUtils;

    private volatile Set<String> tokenHashes;
    private volatile long loadedAt;

    /** 校验令牌强度并返回去除首尾空白后的明文，空值直接拒绝（新项目不保留全局兜底）。 */
    public String requirePlain(String plain) {
        if (!StringUtils.hasText(plain)) {
            throw new BizException(ErrorCode.VALIDATION_ERROR,
                    "内部令牌不能为空，须与网关配置的 xingshu.mcp.gateway.internal-token 一致");
        }
        String token = plain.trim();
        if (token.length() < MIN_TOKEN_LENGTH) {
            throw new BizException(ErrorCode.VALIDATION_ERROR,
                    "内部令牌至少 " + MIN_TOKEN_LENGTH + " 个字符");
        }
        return token;
    }

    public String encrypt(String plain) {
        return cryptoUtils.encrypt(plain);
    }

    /** 明文末 4 位：足够分辨「换没换」，不足以还原令牌。 */
    public String hint(String plain) {
        String value = plain == null ? "" : plain.trim();
        return value.length() <= 4 ? value : value.substring(value.length() - 4);
    }

    /** 解密实例令牌；未配置或密文损坏时返回空串，由调用方给出可读报错。 */
    public String tokenOf(GatewayInstance instance) {
        if (instance == null || !StringUtils.hasText(instance.getInternalTokenCipher())) {
            return "";
        }
        try {
            return cryptoUtils.decrypt(instance.getInternalTokenCipher());
        } catch (Exception e) {
            // 密钥轮换/密文被篡改时不能静默降级成「无令牌」，否则行为退化成鉴权失败难排查
            log.error("网关实例 [{}] 内部令牌解密失败，请重新登记令牌", instance.getName(), e);
            return "";
        }
    }

    /** 入站校验：任一实例令牌命中即放行；库中无任何令牌时一律拒绝（fail-closed）。 */
    public boolean matches(String provided) {
        if (!StringUtils.hasText(provided)) {
            return false;
        }
        Set<String> hashes = currentHashes();
        return !hashes.isEmpty() && hashes.contains(hash(provided.trim()));
    }

    /** 令牌或实例增删改后调用，让下一次校验立刻读到新集合。 */
    public void invalidate() {
        tokenHashes = null;
        loadedAt = 0L;
    }

    private Set<String> currentHashes() {
        Set<String> cached = tokenHashes;
        if (cached != null && System.currentTimeMillis() - loadedAt < CACHE_TTL_MS) {
            return cached;
        }
        synchronized (this) {
            Set<String> current = tokenHashes;
            if (current != null && System.currentTimeMillis() - loadedAt < CACHE_TTL_MS) {
                return current;
            }
            Set<String> loaded = loadHashes();
            tokenHashes = loaded;
            loadedAt = System.currentTimeMillis();
            return loaded;
        }
    }

    private Set<String> loadHashes() {
        // 统计口径包含已禁用实例：停用只影响本端轮询，网关仍可能继续上报。
        // 用字符串列名而非 lambda：该方法在过滤器里高频调用，不依赖 lambda 缓存初始化顺序。
        List<GatewayInstance> instances = instanceMapper.selectList(
                Wrappers.<GatewayInstance>query().select("name", "internal_token_cipher"));
        Set<String> hashes = new HashSet<>();
        for (GatewayInstance instance : instances) {
            String token = tokenOf(instance);
            if (!token.isEmpty()) {
                hashes.add(hash(token));
            }
        }
        return Set.copyOf(hashes);
    }

    private static String hash(String token) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("计算令牌指纹失败", e);
        }
    }
}
