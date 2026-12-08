package com.xingshu.mcp.admin.service;

import com.xingshu.mcp.admin.service.dto.TemplateValidateModels.ValidateResult;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 协议转化模版子集校验（03 篇 §4.4）：
 * - 仅允许插值：{{ .args.x }}、{{ .extendedData }}、{{ ${nacos.dataId/group}.key }}；
 * - 引用的 args 参数名必须与 inputSchema.properties 交叉一致；
 * - body 与 argsToJsonBody/argsToUrlParam/argsToFormBody 互斥，三个开关彼此互斥；
 * - 存在 errorResponseTemplate 时给出版本兼容警告（允许保存）。
 */
@Component
public class TemplateValidator {

    /** 全文插值占位提取 */
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{(.*?)}}", Pattern.DOTALL);
    /** {{ .args.xxx }}（支持嵌套路径） */
    private static final Pattern ARGS_REF = Pattern.compile("^\\.args\\.([a-zA-Z_][a-zA-Z0-9_.]*)$");
    /** {{ ${nacos.dataId/group}.key }} */
    private static final Pattern NACOS_REF = Pattern.compile("^\\$\\{nacos\\.[^{}/]+/[^{}]+}\\.[a-zA-Z0-9_.\\-]+$");

    public ValidateResult validate(Map<String, Object> requestTemplate, Map<String, Object> inputSchema) {
        ValidateResult result = new ValidateResult();
        if (requestTemplate == null) {
            result.getErrors().add("requestTemplate 不能为空");
            result.setValid(false);
            return result;
        }

        Set<String> schemaProps = schemaProperties(inputSchema);
        Set<String> referencedArgs = new LinkedHashSet<>();

        // 1) 采集所有插值字段
        Map<String, String> templatedFields = new LinkedHashMap<>();
        putIfText(templatedFields, "url", stringOf(requestTemplate.get("url")));
        putIfText(templatedFields, "body", stringOf(requestTemplate.get("body")));
        Object headers = requestTemplate.get("headers");
        if (headers instanceof List<?> headerList) {
            for (int i = 0; i < headerList.size(); i++) {
                if (headerList.get(i) instanceof Map<?, ?> header) {
                    putIfText(templatedFields, "headers[" + i + "].value", stringOf(header.get("value")));
                }
            }
        }

        // 2) 子集语法检查 + args 引用收集
        for (Map.Entry<String, String> entry : templatedFields.entrySet()) {
            Matcher matcher = PLACEHOLDER.matcher(entry.getValue());
            while (matcher.find()) {
                String inner = matcher.group(1).trim();
                Matcher argsRef = ARGS_REF.matcher(inner);
                if (argsRef.matches()) {
                    referencedArgs.add(rootOf(argsRef.group(1)));
                } else if (".extendedData".equals(inner) || NACOS_REF.matcher(inner).matches()) {
                    // 合法
                } else {
                    result.getErrors().add("字段 " + entry.getKey() + " 含不支持的模版语法: {{" + inner + "}}");
                }
            }
        }

        // 3) 交叉校验：引用必须存在于 inputSchema；未引用的参数给提示
        for (String arg : referencedArgs) {
            if (!schemaProps.contains(arg)) {
                result.getErrors().add("模版引用的参数 '" + arg + "' 未在 inputSchema.properties 中定义");
            }
        }
        for (String prop : schemaProps) {
            if (!referencedArgs.contains(prop)) {
                result.getWarnings().add("inputSchema 参数 '" + prop + "' 未被模版引用");
            }
        }

        // 4) 互斥校验
        boolean toJson = isTrue(requestTemplate.get("argsToJsonBody"));
        boolean toUrl = isTrue(requestTemplate.get("argsToUrlParam"));
        boolean toForm = isTrue(requestTemplate.get("argsToFormBody"));
        boolean hasBody = StringUtils.hasText(stringOf(requestTemplate.get("body")));
        if (boolCount(toJson, toUrl, toForm) > 1) {
            result.getErrors().add("argsToJsonBody / argsToUrlParam / argsToFormBody 三者互斥，只能开启其一");
        }
        if (hasBody && (toJson || toForm)) {
            result.getErrors().add("body 与 argsToJsonBody/argsToFormBody 互斥：开启参数合成时不能编写 body 模版");
        }

        // 5) 版本兼容警告
        if (StringUtils.hasText(stringOf(requestTemplate.get("errorResponseTemplate")))) {
            result.getWarnings().add("当前网关版本不支持 errorResponseTemplate，保存后不生效（待网关版本评估）");
        }

        result.setValid(result.getErrors().isEmpty());
        return result;
    }

    @SuppressWarnings("unchecked")
    private Set<String> schemaProperties(Map<String, Object> inputSchema) {
        if (inputSchema == null) {
            return Set.of();
        }
        Object props = inputSchema.get("properties");
        if (props instanceof Map<?, ?> map) {
            return (Set<String>) new LinkedHashSet<>(map.keySet());
        }
        return Set.of();
    }

    /** args 嵌套路径取根段，如 a.b → a。 */
    private String rootOf(String path) {
        int dot = path.indexOf('.');
        return dot > 0 ? path.substring(0, dot) : path;
    }

    private void putIfText(Map<String, String> sink, String key, String value) {
        if (StringUtils.hasText(value)) {
            sink.put(key, value);
        }
    }

    private String stringOf(Object value) {
        return value instanceof String s ? s : null;
    }

    private boolean isTrue(Object value) {
        return Boolean.TRUE.equals(value);
    }

    private int boolCount(boolean... flags) {
        int count = 0;
        for (boolean f : flags) {
            if (f) {
                count++;
            }
        }
        return count;
    }
}
