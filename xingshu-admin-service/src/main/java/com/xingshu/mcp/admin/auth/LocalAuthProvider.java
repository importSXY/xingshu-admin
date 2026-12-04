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
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 本地账号密码认证：校验 users.username / users.email + BCrypt 密码，签发平台 JWT。
 *
 * <p>不依赖任何外部认证服务，保证项目开箱可用；账号由引导管理员创建或管理员在「用户管理」中创建。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LocalAuthProvider implements AuthProvider {

    private final UserMapper userMapper;
    private final UserRoleService userRoleService;
    private final JwtTokenProvider tokenProvider;
    private final PasswordEncoder passwordEncoder;

    @Override
    public AuthMode mode() {
        return AuthMode.LOCAL;
    }

    @Override
    public boolean supportsPasswordLogin() {
        return true;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public LoginResponse login(String username, String password) {
        User user = findByLoginName(username);
        // 账号不存在与密码错误统一提示，避免账号枚举
        if (user == null || !StringUtils.hasText(user.getPasswordHash())
                || !passwordEncoder.matches(password, user.getPasswordHash())) {
            throw new BizException(ErrorCode.LOGIN_FAILED);
        }
        if ("DISABLED".equalsIgnoreCase(user.getStatus())) {
            throw new BizException(ErrorCode.USER_DISABLED);
        }
        user.setLastLoginAt(LocalDateTime.now());
        userMapper.updateById(user);

        List<String> roles = AuthViews.ensureRoles(user, userRoleService);
        log.info("本地登录成功: username={}, userId={}", username, user.getId());
        return AuthViews.login(user, roles, tokenProvider.generate(user.getId(), user.getEmail(), roles));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void changePassword(Long userId, String oldPassword, String newPassword) {
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
        if (!StringUtils.hasText(user.getPasswordHash())
                || !passwordEncoder.matches(oldPassword, user.getPasswordHash())) {
            throw new BizException(ErrorCode.PASSWORD_MISMATCH);
        }
        user.setPasswordHash(passwordEncoder.encode(newPassword));
        userMapper.updateById(user);
    }

    /** 支持用户名或邮箱登录（大小写不敏感由数据库排序规则决定）。 */
    private User findByLoginName(String username) {
        if (!StringUtils.hasText(username)) {
            return null;
        }
        String key = username.trim();
        User user = userMapper.selectOne(
                Wrappers.<User>lambdaQuery().eq(User::getUsername, key).last("LIMIT 1"));
        if (user == null) {
            user = userMapper.selectOne(
                    Wrappers.<User>lambdaQuery().eq(User::getEmail, key).last("LIMIT 1"));
        }
        return user;
    }

}
