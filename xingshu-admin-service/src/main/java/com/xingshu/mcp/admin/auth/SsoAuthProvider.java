package com.xingshu.mcp.admin.auth;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.xingshu.mcp.admin.auth.dto.LoginResponse;
import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.ErrorCode;
import com.xingshu.mcp.admin.system.entity.User;
import com.xingshu.mcp.admin.system.mapper.UserMapper;
import com.xingshu.mcp.admin.system.service.UserRoleService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 外部 SSO 认证（OAuth2.0 授权码变体）：code → accessToken → profile → 本地建档 → 平台 JWT。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SsoAuthProvider implements AuthProvider {

    private final SsoClient ssoClient;
    private final JwtTokenProvider tokenProvider;
    private final UserMapper userMapper;
    private final UserRoleService userRoleService;

    @Override
    public AuthMode mode() {
        return AuthMode.SSO;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public LoginResponse loginByCode(String code) {
        String ssoAccessToken = ssoClient.exchangeAccessToken(code);
        SsoClient.SsoProfile profile = ssoClient.fetchProfile(ssoAccessToken);

        User user = userMapper.selectOne(Wrappers.<User>lambdaQuery().eq(User::getEmail, profile.email()));
        if (user == null) {
            user = new User();
            user.setEmail(profile.email());
            user.setEmplId(profile.emplId());
            user.setName(profile.emplName());
            user.setDepartment(profile.department());
            user.setStatus("ACTIVE");
            user.setCreatedAt(LocalDateTime.now());
            user.setLastLoginAt(LocalDateTime.now());
            userMapper.insert(user);
            // 首次登录默认只读角色，由 admin 在「用户管理」提权
            userRoleService.assignDefaultRole(user.getId());
            log.info("SSO 首次登录建档: email={}, userId={}", user.getEmail(), user.getId());
        } else {
            if ("DISABLED".equalsIgnoreCase(user.getStatus())) {
                throw new BizException(ErrorCode.USER_DISABLED);
            }
            user.setEmplId(profile.emplId());
            user.setName(profile.emplName());
            user.setDepartment(profile.department());
            user.setLastLoginAt(LocalDateTime.now());
            userMapper.updateById(user);
        }

        List<String> roles = AuthViews.ensureRoles(user, userRoleService);
        return AuthViews.login(user, roles, tokenProvider.generate(user.getId(), user.getEmail(), roles));
    }

}
