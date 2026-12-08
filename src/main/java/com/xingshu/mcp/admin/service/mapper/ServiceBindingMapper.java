package com.xingshu.mcp.admin.service.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.xingshu.mcp.admin.service.entity.ServiceBinding;
import com.xingshu.mcp.admin.tenant.dto.GroupCountRow;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface ServiceBindingMapper extends BaseMapper<ServiceBinding> {

    /** 各分组的服务数（分组授权页的目录来源）。 */
    @Select("""
            SELECT server_group AS serverGroup, COUNT(*) AS serviceCount
            FROM service_bindings
            GROUP BY server_group
            """)
    List<GroupCountRow> countByServerGroup();
}
