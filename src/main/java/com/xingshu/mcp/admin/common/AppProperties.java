package com.xingshu.mcp.admin.common;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 应用级配置（xingshu.app.*）。
 */
@Data
@Component
@ConfigurationProperties(prefix = "xingshu.app")
public class AppProperties {

    /** 环境标签，顶栏环境徽章展示用：TEST / PROD。 */
    private String envTag = "TEST";

}
