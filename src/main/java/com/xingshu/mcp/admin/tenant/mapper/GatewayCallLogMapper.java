package com.xingshu.mcp.admin.tenant.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.xingshu.mcp.admin.tenant.dto.CallBucketRow;
import com.xingshu.mcp.admin.tenant.dto.CallStatsRow;
import com.xingshu.mcp.admin.tenant.dto.SlowCallRow;
import com.xingshu.mcp.admin.tenant.entity.GatewayCallLog;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface GatewayCallLogMapper extends BaseMapper<GatewayCallLog> {

    /**
     * 慢调用 Top N（PRD L-9：先实现平均耗时 + 最大耗时 + 次数，P95 列入后续优化）。
     */
    @Select("""
            SELECT tool_name AS toolName,
                   server_group AS serverGroup,
                   COUNT(*) AS calls,
                   ROUND(AVG(latency_ms)) AS avgMs,
                   MAX(latency_ms) AS maxMs
            FROM gateway_call_logs
            WHERE called_at >= #{from} AND tool_name <> ''
            GROUP BY tool_name, server_group
            ORDER BY avgMs DESC
            LIMIT #{limit}
            """)
    List<SlowCallRow> selectSlowCalls(@Param("from") LocalDateTime from, @Param("limit") int limit);

    /** 指标卡：窗口内总量 / 失败（被拦截） / 429。 */
    @Select("""
            SELECT COUNT(*) AS total,
                   COALESCE(SUM(CASE WHEN is_error = 1 THEN 1 ELSE 0 END), 0) AS blocked,
                   COALESCE(SUM(CASE WHEN result_code = '429' THEN 1 ELSE 0 END), 0) AS throttled
            FROM gateway_call_logs
            WHERE called_at >= #{from}
            """)
    CallStatsRow selectStats(@Param("from") LocalDateTime from);

    /**
     * 5 分钟粒度调用次数 / 失败数（仪表盘曲线）。
     *
     * <p>桶标签由 {@code called_at} 的字面值截断得出，不依赖会话时区；
     * {@code service} 非空时按 service 列匹配（该列是分组挂载的服务名，多个时逗号拼接）。</p>
     */
    @Select("""
            <script>
            SELECT CONCAT(LPAD(HOUR(called_at), 2, '0'), ':', LPAD(FLOOR(MINUTE(called_at) / 5) * 5, 2, '0')) AS bucket,
                   COUNT(*) AS calls,
                   COALESCE(SUM(CASE WHEN is_error = 1 THEN 1 ELSE 0 END), 0) AS fails
            FROM gateway_call_logs
            WHERE called_at &gt;= #{from} AND called_at &lt; #{to}
            <if test="service != null and service != ''">
                AND FIND_IN_SET(#{service}, service) &gt; 0
            </if>
            GROUP BY CONCAT(LPAD(HOUR(called_at), 2, '0'), ':', LPAD(FLOOR(MINUTE(called_at) / 5) * 5, 2, '0'))
            </script>
            """)
    List<CallBucketRow> selectBuckets(@Param("from") LocalDateTime from, @Param("to") LocalDateTime to,
            @Param("service") String service);

    /** 分批清理历史明细，避免长事务与主从延迟。 */
    @Delete("DELETE FROM gateway_call_logs WHERE called_at < #{before} LIMIT #{batchSize}")
    int deleteBefore(@Param("before") LocalDateTime before, @Param("batchSize") int batchSize);

    /** 批量入库（request_id 不唯一，重试上报可能产生多条）。 */
    @Insert("""
            <script>
            INSERT INTO gateway_call_logs
                (request_id, called_at, instance_id, method, tool_name, service, server_group,
                 tenant_id, tenant_name, api_key_id, key_prefix, client_name, remote_addr, user_agent,
                 result_code, is_error, reject_reason, latency_ms, response_bytes)
            VALUES
            <foreach collection="list" item="it" separator=",">
                (#{it.requestId}, #{it.calledAt}, #{it.instanceId}, #{it.method}, #{it.toolName},
                 #{it.service}, #{it.serverGroup}, #{it.tenantId}, #{it.tenantName}, #{it.apiKeyId},
                 #{it.keyPrefix}, #{it.clientName}, #{it.remoteAddr}, #{it.userAgent},
                 #{it.resultCode}, #{it.isError}, #{it.rejectReason}, #{it.latencyMs}, #{it.responseBytes})
            </foreach>
            </script>
            """)
    int insertBatch(@Param("list") List<GatewayCallLog> list);
}
