package com.xingshu.mcp.admin.auth;

import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.ErrorCode;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Collections;

/**
 * 会话上下文工具。
 */
public final class SecurityUtils {

    private SecurityUtils() {
    }

    public static CurrentUser currentUser() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof CurrentUser user)) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
        return user;
    }

    /** 当前用户邮箱；匿名上下文返回 unknown（用于审计兜底）。 */
    public static String currentEmailOrUnknown() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof CurrentUser user) {
            return user.email();
        }
        return "anonymous";
    }

    public static java.util.List<String> currentRoles() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof CurrentUser user && user.roles() != null) {
            return user.roles();
        }
        return Collections.emptyList();
    }

    /**
     * 数据可见性隔离判定：研发且非管理员时，清单类接口按创建人过滤。
     * admin 全量；viewer 全量只读；匿名上下文不隔离（接口自身鉴权兜底）。
     */
    public static boolean requiresOwnerIsolation() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getPrincipal() instanceof CurrentUser user
                && user.hasRole("DEVELOPER") && !user.hasRole("ADMIN");
    }

    /** 归属判定：创建人等于当前用户邮箱；无归属数据（空创建人）对研发不可见 */
    public static boolean ownedByMe(String createdBy) {
        return createdBy != null && createdBy.equalsIgnoreCase(currentEmailOrUnknown());
    }
}
