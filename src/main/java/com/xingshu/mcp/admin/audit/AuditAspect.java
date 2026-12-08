package com.xingshu.mcp.admin.audit;

import com.xingshu.mcp.admin.audit.entity.AuditLog;
import com.xingshu.mcp.admin.auth.SecurityUtils;
import com.xingshu.mcp.admin.common.SensitiveDataMasker;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.expression.ExpressionParser;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.StandardEvaluationContext;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 审计切面：拦截 @Audited 方法写 audit_logs；审计失败不阻断业务。
 */
@Slf4j
@Aspect
@Component
@RequiredArgsConstructor
public class AuditAspect {

    private static final ExpressionParser PARSER = new SpelExpressionParser();

    private final AuditLogService auditLogService;

    @Around("@annotation(audited)")
    public Object around(ProceedingJoinPoint joinPoint, Audited audited) throws Throwable {
        long start = System.currentTimeMillis();
        String result = "SUCCESS";
        try {
            return joinPoint.proceed();
        } catch (Throwable t) {
            result = "FAIL";
            throw t;
        } finally {
            try {
                record(joinPoint, audited, result, System.currentTimeMillis() - start);
            } catch (Exception e) {
                log.warn("审计记录写入失败（不影响业务）: {}", e.getMessage());
            }
        }
    }

    private void record(ProceedingJoinPoint joinPoint, Audited audited, String result, long costMs) {
        AuditLog logEntry = new AuditLog();
        logEntry.setOperatorEmail(SecurityUtils.currentEmailOrUnknown());
        logEntry.setAction(audited.action());
        logEntry.setTargetType(audited.targetType());
        logEntry.setTargetId(resolveTargetId(joinPoint, audited.targetId()));
        logEntry.setDetail(buildDetail(joinPoint));
        logEntry.setResult(result);
        logEntry.setCostMs(costMs);
        logEntry.setIp(clientIp());
        logEntry.setCreatedAt(LocalDateTime.now());
        auditLogService.save(logEntry);
    }

    /** 目标标识：SpEL 基于方法参数求值，失败返回空串。 */
    private String resolveTargetId(ProceedingJoinPoint joinPoint, String expression) {
        if (expression == null || expression.isBlank()) {
            return "";
        }
        try {
            MethodSignature signature = (MethodSignature) joinPoint.getSignature();
            String[] names = new DefaultParameterNameDiscoverer().getParameterNames(signature.getMethod());
            StandardEvaluationContext context = new StandardEvaluationContext();
            Object[] args = joinPoint.getArgs();
            if (names != null) {
                for (int i = 0; i < names.length; i++) {
                    context.setVariable(names[i], args[i]);
                }
            }
            Object value = PARSER.parseExpression(expression).getValue(context);
            return value == null ? "" : String.valueOf(value);
        } catch (Exception e) {
            return "";
        }
    }

    /** 请求摘要：参数名 → 值（脱敏），跳过 Servlet 类型。 */
    private String buildDetail(ProceedingJoinPoint joinPoint) {
        try {
            MethodSignature signature = (MethodSignature) joinPoint.getSignature();
            String[] names = new DefaultParameterNameDiscoverer().getParameterNames(signature.getMethod());
            Object[] args = joinPoint.getArgs();
            Map<String, Object> params = new LinkedHashMap<>();
            for (int i = 0; i < args.length; i++) {
                if (args[i] instanceof HttpServletRequest) {
                    continue;
                }
                params.put(names != null ? names[i] : ("arg" + i), args[i]);
            }
            return SensitiveDataMasker.maskToJson(params);
        } catch (Exception e) {
            return null;
        }
    }

    private String clientIp() {
        try {
            ServletRequestAttributes attrs = (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
            if (attrs == null) {
                return "";
            }
            HttpServletRequest request = attrs.getRequest();
            String forwarded = request.getHeader("X-Forwarded-For");
            if (forwarded != null && !forwarded.isBlank()) {
                return forwarded.split(",")[0].trim();
            }
            return request.getRemoteAddr();
        } catch (Exception e) {
            return "";
        }
    }
}
