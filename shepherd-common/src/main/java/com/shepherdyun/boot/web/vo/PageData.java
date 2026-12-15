package com.shepherdyun.boot.web.vo;

import lombok.Getter;

import java.util.List;

/**
 * 分页查询的数据载荷，放在 {@link Result#getData()} 里返回（即 {@code Result<PageData<T>>}），
 * 不是与 {@link Result} 平级的另一种响应信封。
 * <p>
 * 刻意用组合而不是把分页字段并进 {@code Result} 或让本类继承 {@code Result}：
 * 信封只有一种，前端一个拦截器统一处理 {@code code/message/traceId}，分页组件只读 {@code data}；
 * 并进信封会让所有非分页响应带上空字段，继承则会多出一种信封，{@code ResultBodyAdvice}
 * 的「已是 Result 则放行」判断与前端拦截器都得额外区分。以后新增游标分页、树形等数据形状也无需改动信封。
 */
@Getter
public class PageData<T> {
    private final long total;
    private final long pages;
    private final long pageNum;
    private final long pageSize;
    private final List<T> records;

    private PageData(long total, long pages, long pageNum, long pageSize, List<T> records) {
        this.total = total;
        this.pages = pages;
        this.pageNum = pageNum;
        this.pageSize = pageSize;
        this.records = records;
    }

    /**
     * 纯工厂：不依赖任何持久层类型。
     * MyBatis-Plus 的 IPage 转换见 {@code com.shepherdyun.boot.mybatis.MpPages#toPageData}。
     */
    public static <T> PageData<T> of(long total, long pages, long pageNum, long pageSize, List<T> records) {
        return new PageData<>(total, pages, pageNum, pageSize, records);
    }
}
