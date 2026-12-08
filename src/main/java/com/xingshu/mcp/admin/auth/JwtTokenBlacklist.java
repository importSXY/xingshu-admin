package com.xingshu.mcp.admin.auth;

import org.springframework.stereotype.Component;

import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * JWT 内存黑名单（登出失效）。一期不引入 Redis，重启后黑名单清空，可接受。
 */
@Component
public class JwtTokenBlacklist {

    /** token → 黑名单截止时间（取 token 原过期时间，便于清理） */
    private final Map<String, Long> blacklist = new ConcurrentHashMap<>();

    public void block(String token, long expireAtEpochMs) {
        cleanup();
        blacklist.put(token, expireAtEpochMs);
    }

    public boolean isBlocked(String token) {
        Long until = blacklist.get(token);
        if (until == null) {
            return false;
        }
        if (until < System.currentTimeMillis()) {
            blacklist.remove(token);
            return false;
        }
        return true;
    }

    private void cleanup() {
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<String, Long>> it = blacklist.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getValue() < now) {
                it.remove();
            }
        }
    }
}
