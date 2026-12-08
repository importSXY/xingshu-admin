package com.xingshu.mcp.admin.apidoc;

import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.ErrorCode;
import com.xingshu.mcp.admin.spi.ApiDocSource;
import com.xingshu.mcp.admin.apidoc.entity.ApiDocSourceConfig;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 接口来源分发器：按 {@code ApiDocSourceConfig.sourceType} 选择 {@link ApiDocSource} 实现。
 *
 * <p>新增来源（Apifox 私有 API、Postman 集合等）时，只需实现 SPI 并注册为 Bean，
 * 浏览与导入逻辑无需改动。</p>
 */
@Component
public class ApiDocSourceRegistry {

    private final List<ApiDocSource> sources;

    public ApiDocSourceRegistry(List<ApiDocSource> sources) {
        this.sources = sources;
    }

    /** 按来源类型取实现；类型为空时按 YApi 处理（兼容存量数据）。 */
    public ApiDocSource resolve(String sourceType) {
        String type = (sourceType == null || sourceType.isBlank()) ? ApiDocSourceConfig.TYPE_YAPI : sourceType;
        for (ApiDocSource source : sources) {
            if (source.supports(type)) {
                return source;
            }
        }
        throw new BizException(ErrorCode.API_DOC_SOURCE_UNAVAILABLE, "不支持的接口来源类型: " + type);
    }

    public List<String> supportedTypes() {
        List<String> types = new ArrayList<>();
        for (ApiDocSource source : sources) {
            types.add(source.sourceType());
        }
        return types;
    }
}
