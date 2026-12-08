package com.xingshu.mcp.admin.auth;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.xingshu.mcp.admin.system.entity.User;
import com.xingshu.mcp.admin.system.mapper.UserMapper;
import com.xingshu.mcp.admin.system.service.UserRoleService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 引导管理员：LOCAL 模式首次启动时自动创建，避免「装好了却进不去」。
 *
 * <p>已存在同名账号则跳过；使用默认密码时打印醒目的告警，提示立即修改。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LocalAdminBootstrap implements ApplicationRunner {

    /** 与 application-dev.yml 保持一致的 dev 弱口令，用于识别「仍在用默认密码」。 */
    private static final String DEFAULT_PASSWORD = "admin123456";

    private final AuthProperties authProperties;
    private final UserMapper userMapper;
    private final UserRoleService userRoleService;
    private final PasswordEncoder passwordEncoder;

    @Override
    public void run(ApplicationArguments args) {
        AuthProperties.Bootstrap cfg = authProperties.getBootstrap();
        if (authProperties.getMode() != AuthMode.LOCAL || !cfg.isEnabled()) {
            return;
        }
        // 拒绝创建空口令管理员：宁可起不来，也不要留下一个无密码的 admin
        if (cfg.getPassword() == null || cfg.getPassword().isBlank()) {
            log.warn("引导管理员已启用但未提供密码（BOOTSTRAP_ADMIN_PASSWORD），已跳过自动创建");
            return;
        }
        try {
            Long exists = userMapper.selectCount(
                    Wrappers.<User>lambdaQuery().eq(User::getUsername, cfg.getUsername()));
            if (exists != null && exists > 0) {
                return;
            }
            User user = new User();
            user.setUsername(cfg.getUsername());
            user.setEmail(cfg.getEmail());
            user.setName(cfg.getDisplayName());
            user.setStatus("ACTIVE");
            user.setPasswordHash(passwordEncoder.encode(cfg.getPassword()));
            user.setCreatedAt(LocalDateTime.now());
            user.setLastLoginAt(null);
            userMapper.insert(user);
            userRoleService.setUserRoles(user.getId(), List.of(UserRoleService.ROLE_ADMIN));
            log.info("已创建引导管理员: username={}, userId={}", cfg.getUsername(), user.getId());
            if (DEFAULT_PASSWORD.equals(cfg.getPassword())) {
                log.warn("""
                        引导管理员仍使用默认密码，请登录后立即修改，或通过环境变量 \
                        BOOTSTRAP_ADMIN_PASSWORD 指定初始密码后再启动""");
            }
        } catch (Exception e) {
            // 数据库尚未就绪时不阻断启动，但要留下明确线索
            log.error("引导管理员创建失败（请确认数据库已初始化）：{}", e.getMessage());
        }
    }

}
