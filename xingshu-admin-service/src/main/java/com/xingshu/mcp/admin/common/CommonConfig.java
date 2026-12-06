package com.xingshu.mcp.admin.common;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * 通用装配：MyBatis-Plus 分页插件、CORS。
 *
 * <p>数据库类型与允许来源均由配置决定，不再写死：
 * <ul>
 *   <li>{@code xingshu.db.type} / 环境变量 {@code DB_TYPE}：MyBatis-Plus {@link DbType} 枚举名</li>
 *   <li>{@code xingshu.cors.allowed-origins} / 环境变量 {@code CORS_ALLOWED_ORIGINS}：逗号分隔，支持通配符</li>
 * </ul>
 */
@Configuration
public class CommonConfig {

    /** MyBatis-Plus 数据库类型，默认 MySQL。 */
    @Value("${xingshu.db.type:MYSQL}")
    private String dbTypeName;

    /** 允许跨域的前端来源，默认仅本地 Vite 开发服务。 */
    @Value("${xingshu.cors.allowed-origins:http://localhost:5173}")
    private String[] allowedOrigins;

    @Bean
    public MybatisPlusInterceptor mybatisPlusInterceptor() {
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
        interceptor.addInnerInterceptor(new PaginationInnerInterceptor(resolveDbType()));
        return interceptor;
    }

    /**
     * 开发期 CORS：由 Security 过滤器链消费，保证预检请求不被 401 拦截。
     * 生产建议由 Nginx 同源反代，从而无需开启跨域。
     */
    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration config = new CorsConfiguration();
        List<String> origins = Arrays.stream(allowedOrigins)
                .filter(origin -> origin != null && !origin.isBlank())
                .map(String::trim)
                .toList();
        config.setAllowedOriginPatterns(origins.isEmpty() ? List.of("http://localhost:5173") : origins);
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("*"));
        config.setExposedHeaders(List.of("X-Refresh-Token"));
        config.setAllowCredentials(true);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        // 只为业务 API 开启跨域：/actuator、/error 等非 API 路径不参与 CORS
        source.registerCorsConfiguration("/api/**", config);
        return source;
    }

    /** 解析数据库类型，配置非法时启动即失败，避免运行期才暴露。 */
    private DbType resolveDbType() {
        try {
            return DbType.valueOf(dbTypeName.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException(
                    "不支持的数据库类型 xingshu.db.type=" + dbTypeName
                            + "，可选值为 MyBatis-Plus DbType 枚举名（如 MYSQL、POSTGRE_SQL、H2）", ex);
        }
    }
}
