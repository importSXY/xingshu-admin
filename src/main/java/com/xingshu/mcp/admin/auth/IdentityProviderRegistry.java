package com.xingshu.mcp.admin.auth;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.xingshu.mcp.admin.auth.entity.IdentityProvider;
import com.xingshu.mcp.admin.auth.mapper.IdentityProviderMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;

/**
 * 已启用身份源的短缓存（默认 30s）：登录/登录页读取不直连数据库；
 * 配置变更后由 {@link #invalidate()} 立即失效，多实例下依赖短 TTL 兜底最终一致。
 */
@Component
@RequiredArgsConstructor
public class IdentityProviderRegistry {

    private static final long TTL_MS = 30_000;

    private final IdentityProviderMapper mapper;

    private volatile Cache cache;

    public List<IdentityProvider> listEnabled() {
        Cache current = cache;
        long now = System.currentTimeMillis();
        if (current == null || current.expiresAt() < now) {
            List<IdentityProvider> rows = mapper.selectList(Wrappers.<IdentityProvider>lambdaQuery()
                    .eq(IdentityProvider::getEnabled, true)
                    .ne(IdentityProvider::getType, IdentityProviderType.LOCAL.name())
                    .orderByAsc(IdentityProvider::getSortOrder)
                    .orderByAsc(IdentityProvider::getId));
            current = new Cache(now + TTL_MS, List.copyOf(rows));
            cache = current;
        }
        return current.rows();
    }

    public Optional<IdentityProvider> findEnabledById(Long id) {
        if (id == null) {
            return Optional.empty();
        }
        return listEnabled().stream().filter(p -> id.equals(p.getId())).findFirst();
    }

    public Optional<IdentityProvider> findEnabledByCode(String code) {
        if (code == null || code.isBlank()) {
            return Optional.empty();
        }
        return listEnabled().stream().filter(p -> code.equalsIgnoreCase(p.getCode())).findFirst();
    }

    public void invalidate() {
        cache = null;
    }

    private record Cache(long expiresAt, List<IdentityProvider> rows) {
    }
}
