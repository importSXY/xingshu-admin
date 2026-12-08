package com.xingshu.mcp.admin.audit;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.xingshu.mcp.admin.audit.entity.AuditLog;
import com.xingshu.mcp.admin.audit.mapper.AuditLogMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;

/**
 * 审计记录写入与分页查询。
 */
@Service
@RequiredArgsConstructor
public class AuditLogService {

    private final AuditLogMapper auditLogMapper;
    private final AuditTargetNameResolver targetNameResolver;

    public void save(AuditLog log) {
        auditLogMapper.insert(log);
    }

    public Page<AuditLog> page(String operator, String targetType, String targetId,
                               LocalDateTime from, LocalDateTime to, long pageNo, long pageSize) {
        Page<AuditLog> page = auditLogMapper.selectPage(new Page<>(pageNo, pageSize),
                Wrappers.<AuditLog>lambdaQuery()
                        .like(StringUtils.hasText(operator), AuditLog::getOperatorEmail, operator)
                        .eq(StringUtils.hasText(targetType), AuditLog::getTargetType, targetType)
                        .like(StringUtils.hasText(targetId), AuditLog::getTargetId, targetId)
                        .ge(from != null, AuditLog::getCreatedAt, from)
                        .le(to != null, AuditLog::getCreatedAt, to)
                        .orderByDesc(AuditLog::getCreatedAt));
        // 对象列的数字 ID 批量解析为显示名（targetName 非持久化，仅本次响应）
        targetNameResolver.enrich(page.getRecords());
        return page;
    }
}
