package com.xingshu.mcp.admin.auth;

import com.xingshu.mcp.admin.auth.identity.ExternalIdentity;
import com.xingshu.mcp.admin.auth.identity.LdapConfig;
import com.xingshu.mcp.admin.common.BizException;
import com.xingshu.mcp.admin.common.ErrorCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import javax.naming.AuthenticationException;
import javax.naming.CommunicationException;
import javax.naming.Context;
import javax.naming.NamingEnumeration;
import javax.naming.NamingException;
import javax.naming.directory.Attribute;
import javax.naming.directory.Attributes;
import javax.naming.directory.SearchControls;
import javax.naming.directory.SearchResult;
import javax.naming.ldap.InitialLdapContext;
import javax.naming.ldap.StartTlsRequest;
import javax.naming.ldap.StartTlsResponse;
import java.util.ArrayList;
import java.util.Hashtable;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * LDAP / AD 认证（JDK 内置 JNDI，无需额外依赖）。
 *
 * <p>两种模式：
 * <ul>
 *   <li>服务账号搜人 + 用户 Bind（默认推荐）：用 bindDn 搜索定位用户 DN，再用用户密码 bind 校验；</li>
 *   <li>用户直接 Bind：按 userDnPattern 拼出用户 DN 直接 bind。</li>
 * </ul>
 * 强制 LDAPS / StartTLS 可配；空密码直接拒绝，避免 LDAP 未认证绑定绕过。</p>
 */
@Slf4j
@Service
public class LdapAuthService {

    /** 引导搜索与属性读取的超时保护 */
    private static final int MAX_SEARCH_RESULTS = 2;

    public ExternalIdentity authenticate(LdapConfig cfg, String username, String password) {
        if (!StringUtils.hasText(username) || password == null || password.isEmpty()) {
            throw new BizException(ErrorCode.LOGIN_FAILED);
        }
        validate(cfg);
        try {
            String userDn;
            Attributes attrs;
            if (StringUtils.hasText(cfg.getUserDnPattern())) {
                userDn = buildUserDn(cfg.getUserDnPattern(), username.trim(), cfg.getBaseDn());
                InitialLdapContext userCtx = openContext(cfg, userDn, password);
                try {
                    attrs = readAttributes(userCtx, userDn, cfg);
                } finally {
                    closeQuietly(userCtx);
                }
            } else {
                InitialLdapContext serviceCtx = openContext(cfg, cfg.getBindDn(), cfg.getBindPassword());
                try {
                    SearchResult sr = searchUser(serviceCtx, cfg, username.trim());
                    userDn = sr.getNameInNamespace();
                    attrs = sr.getAttributes();
                } finally {
                    closeQuietly(serviceCtx);
                }
                // 用用户密码单独 bind 校验，验证失败抛 AuthenticationException
                InitialLdapContext verifyCtx = openContext(cfg, userDn, password);
                closeQuietly(verifyCtx);
            }
            return toIdentity(attrs, userDn, username.trim(), cfg);
        } catch (AuthenticationException e) {
            log.info("LDAP 认证失败（凭据错误）: username={}", username);
            throw new BizException(ErrorCode.LOGIN_FAILED);
        } catch (CommunicationException e) {
            log.warn("LDAP 服务不可达: {}", e.getMessage());
            throw new BizException(ErrorCode.AUTH_EXTERNAL_LOGIN_FAILED, "无法连接 LDAP 服务，请联系管理员");
        } catch (NamingException | IllegalStateException e) {
            log.warn("LDAP 认证异常: username={}, reason={}", username, e.getMessage());
            throw new BizException(ErrorCode.AUTH_EXTERNAL_LOGIN_FAILED, "LDAP 认证失败，请联系管理员");
        }
    }

    private void validate(LdapConfig cfg) {
        if (cfg == null || !StringUtils.hasText(cfg.getHost()) || !StringUtils.hasText(cfg.getBaseDn())) {
            throw new BizException(ErrorCode.VALIDATION_ERROR, "LDAP 配置缺少 host 或 baseDn");
        }
    }

    private InitialLdapContext openContext(LdapConfig cfg, String principal, String credentials) throws NamingException {
        Hashtable<String, String> env = new Hashtable<>();
        env.put(Context.INITIAL_CONTEXT_FACTORY, "com.sun.jndi.ldap.LdapCtxFactory");
        env.put(Context.PROVIDER_URL, providerUrl(cfg));
        env.put("com.sun.jndi.ldap.connect.timeout", String.valueOf(timeout(cfg.getConnectTimeoutMs())));
        env.put("com.sun.jndi.ldap.read.timeout", String.valueOf(timeout(cfg.getReadTimeoutMs())));
        boolean ldaps = providerUrl(cfg).startsWith("ldaps://");
        if (ldaps) {
            env.put(Context.SECURITY_PROTOCOL, "ssl");
        }
        boolean startTls = !ldaps && Boolean.TRUE.equals(cfg.getStartTls());
        boolean hasPrincipal = StringUtils.hasText(principal);
        if (!startTls && hasPrincipal) {
            env.put(Context.SECURITY_AUTHENTICATION, "simple");
            env.put(Context.SECURITY_PRINCIPAL, principal);
            env.put(Context.SECURITY_CREDENTIALS, credentials == null ? "" : credentials);
        }
        InitialLdapContext ctx = new InitialLdapContext(env, null);
        if (startTls) {
            try {
                StartTlsResponse tls = (StartTlsResponse) ctx.extendedOperation(new StartTlsRequest());
                tls.negotiate();
                if (hasPrincipal) {
                    ctx.addToEnvironment(Context.SECURITY_AUTHENTICATION, "simple");
                    ctx.addToEnvironment(Context.SECURITY_PRINCIPAL, principal);
                    ctx.addToEnvironment(Context.SECURITY_CREDENTIALS, credentials == null ? "" : credentials);
                    ctx.reconnect(null);
                }
            } catch (NamingException e) {
                closeQuietly(ctx);
                throw e;
            } catch (java.io.IOException e) {
                closeQuietly(ctx);
                throw new NamingException("StartTLS 协商失败: " + e.getMessage());
            }
        }
        return ctx;
    }

    private String providerUrl(LdapConfig cfg) {
        String raw = cfg.getHost() == null ? "" : cfg.getHost().trim();
        boolean explicitLdaps = raw.startsWith("ldaps://");
        boolean explicitLdap = raw.startsWith("ldap://");
        String scheme = (explicitLdaps || explicitLdap)
                ? (explicitLdaps ? "ldaps://" : (Boolean.TRUE.equals(cfg.getSslEnabled()) ? "ldaps://" : "ldap://"))
                : (Boolean.TRUE.equals(cfg.getSslEnabled()) ? "ldaps://" : "ldap://");
        String hostPort = explicitLdaps ? raw.substring(8) : explicitLdap ? raw.substring(7) : raw;
        hostPort = hostPort.replaceAll("/+$", "");
        if (hostPort.contains(":")) {
            return scheme + hostPort;
        }
        int port = cfg.getPort() != null ? cfg.getPort() : ("ldaps://".equals(scheme) ? 636 : 389);
        return scheme + hostPort + ":" + port;
    }

    private int timeout(Integer value) {
        return value != null && value > 0 ? value : 3000;
    }

    private SearchResult searchUser(InitialLdapContext ctx, LdapConfig cfg, String username) throws NamingException {
        String filter = StringUtils.hasText(cfg.getUserSearchFilter())
                ? cfg.getUserSearchFilter().replace("{0}", escapeFilter(username))
                : "(uid=" + escapeFilter(username) + ")";
        SearchControls sc = new SearchControls();
        sc.setSearchScope(SearchControls.SUBTREE_SCOPE);
        sc.setCountLimit(MAX_SEARCH_RESULTS);
        sc.setReturningAttributes(returningAttributes(cfg));
        List<SearchResult> matches = new ArrayList<>();
        NamingEnumeration<SearchResult> results = ctx.search(cfg.getBaseDn(), filter, sc);
        try {
            while (results.hasMore()) {
                matches.add(results.next());
            }
        } finally {
            closeQuietly(results);
        }
        if (matches.isEmpty()) {
            throw new AuthenticationException("LDAP 用户不存在");
        }
        if (matches.size() > 1) {
            throw new IllegalStateException("LDAP 搜索命中多个用户，请收紧 userSearchFilter");
        }
        return matches.get(0);
    }

    private Attributes readAttributes(InitialLdapContext ctx, String userDn, LdapConfig cfg) throws NamingException {
        return ctx.getAttributes(userDn, returningAttributes(cfg));
    }

    private String[] returningAttributes(LdapConfig cfg) {
        LdapConfig.AttributeMapping m = cfg.getAttributeMapping();
        Set<String> attrs = new LinkedHashSet<>();
        if (m != null) {
            addIfText(attrs, m.getUsername());
            addIfText(attrs, m.getEmail());
            addIfText(attrs, m.getName());
            addIfText(attrs, m.getExternalId());
        }
        attrs.add("entryUUID");
        attrs.add("objectGUID");
        return attrs.toArray(String[]::new);
    }

    private void addIfText(Set<String> attrs, String value) {
        if (StringUtils.hasText(value)) {
            attrs.add(value.trim());
        }
    }

    private ExternalIdentity toIdentity(Attributes attrs, String userDn, String inputUsername, LdapConfig cfg) {
        LdapConfig.AttributeMapping m = cfg.getAttributeMapping() != null
                ? cfg.getAttributeMapping() : new LdapConfig.AttributeMapping();
        String username = attrValue(attrs, m.getUsername());
        String email = attrValue(attrs, m.getEmail());
        String name = attrValue(attrs, m.getName());
        String externalId = attrValue(attrs, m.getExternalId());
        if (!StringUtils.hasText(externalId)) {
            externalId = attrValue(attrs, "entryUUID");
        }
        if (!StringUtils.hasText(externalId)) {
            externalId = attrValue(attrs, "objectGUID");
        }
        if (!StringUtils.hasText(externalId)) {
            externalId = userDn;
        }
        if (!StringUtils.hasText(username)) {
            username = inputUsername;
        }
        if (!StringUtils.hasText(name)) {
            name = username;
        }
        return new ExternalIdentity(externalId, username.trim(),
                StringUtils.hasText(email) ? email.trim() : null, name.trim());
    }

    private String attrValue(Attributes attrs, String name) {
        if (attrs == null || !StringUtils.hasText(name)) {
            return null;
        }
        try {
            Attribute attr = attrs.get(name);
            if (attr == null || attr.size() == 0) {
                return null;
            }
            Object value = attr.get();
            if (value == null) {
                return null;
            }
            if (value instanceof byte[] bytes) {
                return bytesToHex(bytes);
            }
            return String.valueOf(value);
        } catch (NamingException e) {
            return null;
        }
    }

    private String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    private String buildUserDn(String pattern, String username, String baseDn) {
        String dn = pattern.trim().replace("{0}", escapeDnValue(username));
        if (StringUtils.hasText(baseDn) && !dn.toLowerCase().endsWith(baseDn.trim().toLowerCase())) {
            dn = dn + "," + baseDn.trim();
        }
        return dn;
    }

    /** RFC 4515 过滤器值转义，防止 LDAP 注入。 */
    private String escapeFilter(String value) {
        StringBuilder sb = new StringBuilder(value.length());
        for (char c : value.toCharArray()) {
            switch (c) {
                case '\\' -> sb.append("\\5c");
                case '*' -> sb.append("\\2a");
                case '(' -> sb.append("\\28");
                case ')' -> sb.append("\\29");
                case '\0' -> sb.append("\\00");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }

    /** RFC 4514 RDN 值转义。 */
    private String escapeDnValue(String value) {
        StringBuilder sb = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == ',' || c == '+' || c == '"' || c == '\\' || c == '<' || c == '>' || c == ';'
                    || (i == 0 && (c == ' ' || c == '#')) || (i == value.length() - 1 && c == ' ')) {
                sb.append('\\');
            }
            sb.append(c);
        }
        return sb.toString();
    }

    private void closeQuietly(InitialLdapContext ctx) {
        if (ctx != null) {
            try {
                ctx.close();
            } catch (Exception ignored) {
                // ignore
            }
        }
    }

    private void closeQuietly(NamingEnumeration<?> enumeration) {
        if (enumeration != null) {
            try {
                enumeration.close();
            } catch (Exception ignored) {
                // ignore
            }
        }
    }
}
