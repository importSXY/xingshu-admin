package com.xingshu.mcp.admin.system.controller;

import com.xingshu.mcp.admin.auth.SecurityUtils;
import com.xingshu.mcp.admin.common.PageResult;
import com.xingshu.mcp.admin.common.Result;
import com.xingshu.mcp.admin.system.service.UserService;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 用户管理（admin）。
 */
@RestController
@RequestMapping("/api/v1/users")
@RequiredArgsConstructor
public class UserController {

    private final UserService userService;

    @GetMapping
    @PreAuthorize("hasRole('ADMIN')")
    public Result<PageResult<UserService.UserListItem>> list(@RequestParam(required = false) String keyword,
                                                             @RequestParam(defaultValue = "1") long pageNo,
                                                             @RequestParam(defaultValue = "20") long pageSize) {
        return Result.ok(userService.pageUsers(keyword, pageNo, pageSize));
    }

    /** admin 新建本地账号（local 模式下用于给团队开号）。 */
    @PostMapping
    @PreAuthorize("hasRole('ADMIN')")
    public Result<Long> create(@Validated @RequestBody CreateUserRequest request) {
        return Result.ok(userService.createUser(request.getUsername(), request.getName(), request.getEmail(),
                request.getPassword(), request.getRoles()));
    }

    /** admin 重置本地账号密码。 */
    @PostMapping("/{id}/password")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<Void> resetPassword(@PathVariable("id") Long id,
                                      @Validated @RequestBody ResetPasswordRequest request) {
        userService.resetPassword(id, request.getNewPassword());
        return Result.ok();
    }

    /** admin 启用 / 禁用用户。 */
    @PutMapping("/{id}/status")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<Void> updateStatus(@PathVariable("id") Long id,
                                     @Validated @RequestBody UpdateStatusRequest request) {
        userService.updateStatus(id, request.getStatus(), SecurityUtils.currentUser().userId());
        return Result.ok();
    }

    /** admin 调整用户角色（一期一人一角，传首个生效）。 */
    @PutMapping("/{id}/roles")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<Void> updateRoles(@PathVariable("id") Long id,
                                    @Validated @RequestBody UpdateRolesRequest request) {
        userService.updateRoles(id, request.getRoles());
        return Result.ok();
    }

    @Data
    public static class UpdateRolesRequest {
        @NotEmpty(message = "roles 不能为空")
        private List<String> roles;
    }

    @Data
    public static class UpdateStatusRequest {
        @NotBlank(message = "状态不能为空")
        private String status;
    }

    @Data
    public static class CreateUserRequest {
        @NotBlank(message = "用户名不能为空")
        private String username;
        @NotBlank(message = "邮箱不能为空")
        @Email(message = "邮箱格式不正确")
        private String email;
        private String name;
        @NotBlank(message = "初始密码不能为空")
        @Size(min = 6, max = 64, message = "密码长度需在 6-64 位之间")
        private String password;
        private List<String> roles;
    }

    @Data
    public static class ResetPasswordRequest {
        @NotBlank(message = "新密码不能为空")
        @Size(min = 6, max = 64, message = "密码长度需在 6-64 位之间")
        private String newPassword;
    }
}
