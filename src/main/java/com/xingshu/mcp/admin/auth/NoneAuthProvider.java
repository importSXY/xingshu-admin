package com.xingshu.mcp.admin.auth;

import com.xingshu.mcp.admin.system.service.UserRoleService;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 关闭认证模式：所有请求放行，并以匿名管理员身份执行，便于本地体验与内网演示。
 *
 * <p>切勿在生产开启；启动时会打印告警。
 */
@Component
public class NoneAuthProvider implements AuthProvider {

    /** 匿名管理员固定身份（userId=0 不与真实用户冲突）。 */
    public static final Long ANONYMOUS_ID = 0L;

    public static final String ANONYMOUS_EMAIL = "anonymous@local";

    @Override
    public AuthMode mode() {
        return AuthMode.NONE;
    }

    @Override
    public CurrentUser anonymousUser() {
        return new CurrentUser(ANONYMOUS_ID, ANONYMOUS_EMAIL, List.of(UserRoleService.ROLE_ADMIN));
    }

}
