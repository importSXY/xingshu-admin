package com.xingshu.mcp.admin;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * MCP 网关管理平台后端入口。
 */
@EnableScheduling
@SpringBootApplication
@MapperScan("com.xingshu.mcp.admin.**.mapper")
public class McpGatewayAdminApplication {

    public static void main(String[] args) {
        SpringApplication.run(McpGatewayAdminApplication.class, args);
    }
}
