package com.xingshu.mcp.admin.audit.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.xingshu.mcp.admin.audit.entity.AuditLog;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface AuditLogMapper extends BaseMapper<AuditLog> {
}
