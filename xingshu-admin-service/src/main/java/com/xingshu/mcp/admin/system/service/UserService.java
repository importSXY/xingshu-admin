package com.xingshu.mcp.admin.system.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.xingshu.mcp.admin.audit.Audited;
import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.ErrorCode;
import com.xingshu.mcp.admin.common.PageResult;
import com.xingshu.mcp.admin.system.entity.User;
import com.xingshu.mcp.admin.system.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 用户管理（admin 维护用户与角色分配）。
 */
@Service
@RequiredArgsConstructor
public class UserService {

    private final UserMapper userMapper;
    private final UserRoleService userRoleService;
    private final PasswordEncoder passwordEncoder;

    public PageResult<UserListItem> pageUsers(String keyword, long pageNo, long pageSize) {
        Page<User> page = userMapper.selectPage(new Page<>(pageNo, pageSize),
                Wrappers.<User>lambdaQuery()
                        .and(StringUtils.hasText(keyword),
                                q -> q.like(User::getEmail, keyword).or().like(User::getName, keyword))
                        .orderByDesc(User::getCreatedAt));
        Map<Long, List<String>> roleMap = userRoleService.roleCodesOfUsers(
                page.getRecords().stream().map(User::getId).toList());
        return PageResult.from(page, u -> {
            UserListItem item = new UserListItem();
            item.id = u.getId();
            item.email = u.getEmail();
            item.name = u.getName();
            item.emplId = u.getEmplId();
            item.department = u.getDepartment();
            item.status = u.getStatus();
            item.lastLoginAt = u.getLastLoginAt() == null ? null : u.getLastLoginAt().toString();
            item.roles = roleMap.getOrDefault(u.getId(), List.of());
            return item;
        });
    }

    @Audited(action = "user.updateRoles", targetType = "user", targetId = "#userId")
    public void updateRoles(Long userId, List<String> roleCodes) {
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "用户不存在: " + userId);
        }
        userRoleService.setUserRoles(userId, roleCodes);
    }

    /** admin 新建本地账号（local 模式使用；SSO 模式下账号由登录自动建档）。 */
    @Audited(action = "user.create", targetType = "user")
    @Transactional(rollbackFor = Exception.class)
    public Long createUser(String username, String name, String email, String password, List<String> roleCodes) {
        String loginName = username == null ? "" : username.trim();
        String mail = email == null ? "" : email.trim();
        if (loginName.isEmpty() || mail.isEmpty()) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "用户名与邮箱不能为空");
        }
        Long sameName = userMapper.selectCount(Wrappers.<User>lambdaQuery().eq(User::getUsername, loginName));
        if (sameName != null && sameName > 0) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "用户名已存在: " + loginName);
        }
        Long sameMail = userMapper.selectCount(Wrappers.<User>lambdaQuery().eq(User::getEmail, mail));
        if (sameMail != null && sameMail > 0) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "邮箱已存在: " + mail);
        }
        User user = new User();
        user.setUsername(loginName);
        user.setEmail(mail);
        user.setName(name == null || name.isBlank() ? loginName : name.trim());
        user.setStatus("ACTIVE");
        user.setPasswordHash(passwordEncoder.encode(password));
        user.setCreatedAt(LocalDateTime.now());
        userMapper.insert(user);
        userRoleService.setUserRoles(user.getId(),
                roleCodes == null || roleCodes.isEmpty() ? List.of(UserRoleService.ROLE_VIEWER) : roleCodes);
        return user.getId();
    }

    /** admin 重置本地账号密码。 */
    @Audited(action = "user.resetPassword", targetType = "user", targetId = "#userId")
    public void resetPassword(Long userId, String newPassword) {
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "用户不存在: " + userId);
        }
        user.setPasswordHash(passwordEncoder.encode(newPassword));
        userMapper.updateById(user);
    }

    /**
     * 用户列表项（含角色）。
     */
    public static class UserListItem {
        public Long id;
        public String email;
        public String name;
        public String emplId;
        public String department;
        public String status;
        public String lastLoginAt;
        public List<String> roles;
    }
}
