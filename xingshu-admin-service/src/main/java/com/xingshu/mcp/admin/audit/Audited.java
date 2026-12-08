package com.xingshu.mcp.admin.audit;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 操作审计注解：所有写操作（CRUD/发布/导入/启停/调试调用）强制审计。
 * 切面写 audit_logs：操作人/动作/目标/脱敏摘要/结果/耗时/IP/时间。
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface Audited {

    /** 动作，如 service.create / tool.update / draft.publish */
    String action();

    /** 目标类型：service/tool/draft/user/instance/api-doc-source 等 */
    String targetType();

    /** 目标标识 SpEL（基于方法参数求值），如 "#name" 或 "#id + ':' + #toolName" */
    String targetId() default "";
}
