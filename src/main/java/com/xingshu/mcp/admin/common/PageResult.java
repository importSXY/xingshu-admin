package com.xingshu.mcp.admin.common;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.Data;

import java.io.Serializable;
import java.util.List;
import java.util.function.Function;

/**
 * 统一分页响应：{total, pageNo, pageSize, list}
 */
@Data
public class PageResult<T> implements Serializable {

    private long total;
    private long pageNo;
    private long pageSize;
    private List<T> list;

    public static <T> PageResult<T> of(long total, long pageNo, long pageSize, List<T> list) {
        PageResult<T> r = new PageResult<>();
        r.total = total;
        r.pageNo = pageNo;
        r.pageSize = pageSize;
        r.list = list;
        return r;
    }

    public static <E, T> PageResult<T> from(Page<E> page, Function<E, T> mapper) {
        return of(page.getTotal(), page.getCurrent(), page.getSize(),
                page.getRecords().stream().map(mapper).toList());
    }
}
