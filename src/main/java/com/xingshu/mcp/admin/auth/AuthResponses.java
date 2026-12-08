package com.xingshu.mcp.admin.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xingshu.mcp.admin.common.ErrorCode;
import com.xingshu.mcp.admin.common.Result;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 统一写出鉴权/授权失败的 JSON 响应。
 *
 * <p>Spring Security 的 entry point / access denied handler 与 JWT 过滤器此前各写一份
 * 响应体，字段与编码容易漂移；收敛到一处后只保留一种契约。
 */
public final class AuthResponses {

    private AuthResponses() {
    }

    public static void write(HttpServletResponse response, ObjectMapper objectMapper,
                             int httpStatus, ErrorCode errorCode) throws IOException {
        response.setStatus(httpStatus);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(objectMapper.writeValueAsString(
                Result.error(errorCode.getCode(), errorCode.getDefaultMessage())));
    }
}
