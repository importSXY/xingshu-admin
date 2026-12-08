package com.xingshu.mcp.admin.system.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.ErrorCode;
import com.xingshu.mcp.admin.system.entity.Role;
import com.xingshu.mcp.admin.system.entity.UserRole;
import com.xingshu.mcp.admin.system.mapper.RoleMapper;
import com.xingshu.mcp.admin.system.mapper.UserRoleMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 角色查询与分配（一期一人一角，结构预留多对多）。
 */
@Service
@RequiredArgsConstructor
public class UserRoleService {

    public static final String ROLE_ADMIN = "admin";
    public static final String ROLE_DEVELOPER = "developer";
    public static final String ROLE_VIEWER = "viewer";

    private final RoleMapper roleMapper;
    private final UserRoleMapper userRoleMapper;

    public List<String> roleCodesOf(Long userId) {
        List<Long> roleIds = userRoleMapper.selectList(
                        Wrappers.<UserRole>lambdaQuery().eq(UserRole::getUserId, userId))
                .stream().map(UserRole::getRoleId).toList();
        if (roleIds.isEmpty()) {
            return List.of();
        }
        return roleMapper.selectBatchIds(roleIds).stream().map(Role::getCode).toList();
    }

    public Map<Long, List<String>> roleCodesOfUsers(Collection<Long> userIds) {
        Map<Long, List<String>> result = new HashMap<>();
        if (userIds == null || userIds.isEmpty()) {
            return result;
        }
        List<UserRole> links = userRoleMapper.selectList(
                Wrappers.<UserRole>lambdaQuery().in(UserRole::getUserId, userIds));
        if (links.isEmpty()) {
            return result;
        }
        Map<Long, String> roleIdToCode = new HashMap<>();
        roleMapper.selectList(Wrappers.emptyWrapper())
                .forEach(r -> roleIdToCode.put(r.getId(), r.getCode()));
        for (UserRole link : links) {
            String code = roleIdToCode.get(link.getRoleId());
            if (code != null) {
                result.computeIfAbsent(link.getUserId(), k -> new java.util.ArrayList<>()).add(code);
            }
        }
        return result;
    }

    public Long roleIdByCode(String code) {
        Role role = roleMapper.selectOne(Wrappers.<Role>lambdaQuery().eq(Role::getCode, code));
        if (role == null) {
            throw new BizException(ErrorCode.SYSTEM_ERROR, "角色不存在: " + code);
        }
        return role.getId();
    }

    /** 首次登录建档时赋予默认只读角色。 */
    public void assignDefaultRole(Long userId) {
        Long roleId = roleIdByCode(ROLE_VIEWER);
        ensureLink(userId, roleId);
    }

    /** 覆盖式设置用户角色（一期仅取第一个角色）。 */
    @Transactional(rollbackFor = Exception.class)
    public void setUserRoles(Long userId, List<String> roleCodes) {
        if (roleCodes == null || roleCodes.isEmpty()) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "角色不能为空");
        }
        userRoleMapper.delete(Wrappers.<UserRole>lambdaQuery().eq(UserRole::getUserId, userId));
        for (String code : roleCodes.stream().distinct().toList()) {
            ensureLink(userId, roleIdByCode(code));
        }
    }

    private void ensureLink(Long userId, Long roleId) {
        Long exists = userRoleMapper.selectCount(Wrappers.<UserRole>lambdaQuery()
                .eq(UserRole::getUserId, userId).eq(UserRole::getRoleId, roleId));
        if (exists == null || exists == 0) {
            UserRole link = new UserRole();
            link.setUserId(userId);
            link.setRoleId(roleId);
            userRoleMapper.insert(link);
        }
    }
}
