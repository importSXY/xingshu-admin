package com.xingshu.mcp.admin.auth;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.xingshu.mcp.admin.auth.dto.LoginResponse;
import com.xingshu.mcp.admin.auth.entity.IdentityProvider;
import com.xingshu.mcp.admin.auth.entity.UserIdentity;
import com.xingshu.mcp.admin.auth.identity.ExternalIdentity;
import com.xingshu.mcp.admin.auth.identity.ProvisionPolicy;
import com.xingshu.mcp.admin.auth.mapper.UserIdentityMapper;
import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.ErrorCode;
import com.xingshu.mcp.admin.system.entity.User;
import com.xingshu.mcp.admin.system.mapper.UserMapper;
import com.xingshu.mcp.admin.system.service.UserRoleService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 外部身份 → 平台用户解析：命中映射直接登录；未命中按邮箱/用户名绑定已有用户；
 * 仍无法匹配时按身份源策略 JIT 自动建档（默认 viewer）。最终统一签发平台 JWT。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class IdentityResolver {

    private static final Set<String> KNOWN_ROLES = Set.of(
            UserRoleService.ROLE_ADMIN, UserRoleService.ROLE_DEVELOPER, UserRoleService.ROLE_VIEWER);

    private final UserMapper userMapper;
    private final UserIdentityMapper identityMapper;
    private final UserRoleService userRoleService;
    private final JwtTokenProvider tokenProvider;

    @Transactional(rollbackFor = Exception.class)
    public LoginResponse login(IdentityProvider provider, ExternalIdentity ext, ProvisionPolicy policy) {
        if (ext == null || !StringUtils.hasText(ext.externalId())) {
            throw new BizException(ErrorCode.AUTH_EXTERNAL_LOGIN_FAILED, "身份源未返回稳定的用户标识");
        }
        checkAllowedDomain(ext.email(), policy);
        LocalDateTime now = LocalDateTime.now();

        UserIdentity identity = identityMapper.selectOne(Wrappers.<UserIdentity>lambdaQuery()
                .eq(UserIdentity::getProviderId, provider.getId())
                .eq(UserIdentity::getExternalId, ext.externalId())
                .last("LIMIT 1"));
        User user = null;
        boolean firstBind = false;
        if (identity != null) {
            user = userMapper.selectById(identity.getUserId());
            if (user == null) {
                // 历史脏数据：用户已删除，清理映射后按首登处理
                identityMapper.deleteById(identity.getId());
                identity = null;
            }
        }
        if (identity == null) {
            user = matchExistingUser(ext);
            if (user != null) {
                if ("DISABLED".equalsIgnoreCase(user.getStatus())) {
                    throw new BizException(ErrorCode.USER_DISABLED);
                }
                identity = new UserIdentity();
                identity.setUserId(user.getId());
                identity.setProviderId(provider.getId());
                identity.setExternalId(ext.externalId());
                identity.setExternalUsername(ext.username());
                identity.setExternalEmail(ext.email());
                identity.setCreatedAt(now);
                identity.setLastLoginAt(now);
                identityMapper.insert(identity);
                log.info("外部身份绑定已有账号: provider={}, userId={}, externalId={}",
                        provider.getCode(), user.getId(), ext.externalId());
            } else {
                if (!policy.autoProvision()) {
                    throw new BizException(ErrorCode.AUTH_PROVISION_DISABLED);
                }
                user = provisionUser(provider, ext, policy, now);
                identity = new UserIdentity();
                identity.setUserId(user.getId());
                identity.setProviderId(provider.getId());
                identity.setExternalId(ext.externalId());
                identity.setExternalUsername(ext.username());
                identity.setExternalEmail(ext.email());
                identity.setCreatedAt(now);
                identity.setLastLoginAt(now);
                identityMapper.insert(identity);
                firstBind = true;
                log.info("外部身份自动建档: provider={}, userId={}, username={}",
                        provider.getCode(), user.getId(), user.getUsername());
            }
        }

        if ("DISABLED".equalsIgnoreCase(user.getStatus())) {
            throw new BizException(ErrorCode.USER_DISABLED);
        }

        identity.setLastLoginAt(now);
        identityMapper.updateById(identity);
        user.setLastLoginAt(now);
        userMapper.updateById(user);

        List<String> roles;
        if (firstBind) {
            String role = policy.defaultRole();
            if (!StringUtils.hasText(role) || !KNOWN_ROLES.contains(role)) {
                role = UserRoleService.ROLE_VIEWER;
            }
            userRoleService.setUserRoles(user.getId(), List.of(role));
            roles = List.of(role);
        } else {
            roles = AuthViews.ensureRoles(user, userRoleService);
        }
        String token = tokenProvider.generate(user.getId(), user.getEmail(), roles);
        return AuthViews.login(user, roles, token);
    }

    private void checkAllowedDomain(String email, ProvisionPolicy policy) {
        List<String> domains = policy.allowedEmailDomains();
        if (domains == null || domains.isEmpty()) {
            return;
        }
        if (!StringUtils.hasText(email)) {
            throw new BizException(ErrorCode.AUTH_DOMAIN_NOT_ALLOWED);
        }
        String domain = email.substring(email.lastIndexOf('@') + 1).toLowerCase(Locale.ROOT);
        boolean allowed = domains.stream()
                .filter(StringUtils::hasText)
                .map(d -> d.trim().toLowerCase(Locale.ROOT))
                .anyMatch(d -> d.equals(domain));
        if (!allowed) {
            throw new BizException(ErrorCode.AUTH_DOMAIN_NOT_ALLOWED);
        }
    }

    private User matchExistingUser(ExternalIdentity ext) {
        if (StringUtils.hasText(ext.email())) {
            User byEmail = userMapper.selectOne(Wrappers.<User>lambdaQuery()
                    .eq(User::getEmail, ext.email().trim()).last("LIMIT 1"));
            if (byEmail != null) {
                return byEmail;
            }
        }
        if (StringUtils.hasText(ext.username())) {
            return userMapper.selectOne(Wrappers.<User>lambdaQuery()
                    .eq(User::getUsername, ext.username().trim()).last("LIMIT 1"));
        }
        return null;
    }

    private User provisionUser(IdentityProvider provider, ExternalIdentity ext, ProvisionPolicy policy,
                               LocalDateTime now) {
        String baseUsername = sanitizeUsername(ext.username(), ext.externalId());
        String username = uniqueUsername(baseUsername, provider.getCode());
        String email = uniqueEmail(ext.email(), username + "@" + provider.getCode() + ".external");
        User user = new User();
        user.setUsername(username);
        user.setEmail(email);
        user.setName(StringUtils.hasText(ext.name()) ? truncate(ext.name().trim(), 64) : username);
        // 外部账号无本地口令：passwordHash 留空，无法走本地密码登录
        user.setPasswordHash(null);
        user.setStatus("ACTIVE");
        user.setCreatedAt(now);
        userMapper.insert(user);
        return user;
    }

    private String sanitizeUsername(String username, String fallback) {
        String value = StringUtils.hasText(username) ? username.trim() : fallback;
        value = value.replaceAll("[\\s@]+", "_").replaceAll("[^A-Za-z0-9._-]", "");
        if (value.isBlank()) {
            value = "user";
        }
        return truncate(value, 48);
    }

    private String uniqueUsername(String base, String providerCode) {
        String candidate = base;
        if (usernameExists(candidate)) {
            candidate = truncate(base + "_" + providerCode, 60);
        }
        int seq = 1;
        while (usernameExists(candidate)) {
            candidate = truncate(base + "_" + providerCode + "_" + seq, 60);
            if (++seq > 1000) {
                throw new BizException(ErrorCode.SYSTEM_ERROR, "无法生成唯一用户名");
            }
        }
        return candidate;
    }

    private boolean usernameExists(String username) {
        Long count = userMapper.selectCount(Wrappers.<User>lambdaQuery().eq(User::getUsername, username));
        return count != null && count > 0;
    }

    private String uniqueEmail(String externalEmail, String fallback) {
        String candidate = StringUtils.hasText(externalEmail) ? externalEmail.trim() : fallback;
        if (!emailExists(candidate)) {
            return candidate;
        }
        int at = candidate.lastIndexOf('@');
        String local = at > 0 ? candidate.substring(0, at) : candidate;
        String domain = at > 0 ? candidate.substring(at) : "@external";
        int seq = 1;
        String result = candidate;
        while (emailExists(result)) {
            result = local + "+" + seq + domain;
            if (++seq > 1000) {
                throw new BizException(ErrorCode.SYSTEM_ERROR, "无法生成唯一邮箱");
            }
        }
        return result;
    }

    private boolean emailExists(String email) {
        Long count = userMapper.selectCount(Wrappers.<User>lambdaQuery().eq(User::getEmail, email));
        return count != null && count > 0;
    }

    private String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }
}
