package com.codemark.common.result;

import com.baomidou.mybatisplus.core.metadata.IPage;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Getter;

import java.io.Serializable;
import java.util.List;

/**
 * 分页响应的统一信封（契约 {@code frontend/docs/api.md} 0.6）。
 *
 * <p>MyBatis-Plus 的 {@code IPage} 字段名与契约不同（{@code current} vs {@code page}），
 * 这个换名必须全服务只做一次 —— 收敛到这里之后，Controller 直接返回
 * {@code PageVO.of(page)}，不再出现「这里叫 current、那里叫 page」的漂移。</p>
 *
 * <h3>为什么数字字段是 int 而不是 long</h3>
 * <p>{@code JacksonConfig} 把所有 {@code Long/long} 序列化成字符串（雪花 ID 防
 * JS 精度丢失的全局规则）。契约 0.6 要求 total/page/size/pages 是<b>数字</b>，
 * 所以这里必须用 int —— total 超过 int 上限（约 21 亿）时 {@link #toInt(long)}
 * 直接抛异常炸出来，绝不静默溢出成负数。</p>
 *
 * @param records 当前页数据
 * @param total   真实总条数 —— 无论参数怎么错，这个字段永远说真话（前端靠它算总页数）
 * @param page    当前页码（从 1 开始）
 * @param size    每页条数
 * @param pages   总页数
 */
@Getter
@Schema(name = "PageVO", description = "统一分页响应")
public class PageVO<T> implements Serializable {

    private static final long serialVersionUID = 1L;

    private final List<T> records;
    private final int total;
    private final int page;
    private final int size;
    private final int pages;

    private PageVO(List<T> records, int total, int page, int size, int pages) {
        this.records = records;
        this.total = total;
        this.page = page;
        this.size = size;
        this.pages = pages;
    }

    /** IPage 的记录类型即响应类型时的快捷工厂 */
    public static <T> PageVO<T> of(IPage<T> p) {
        return of(p, p.getRecords());
    }

    /**
     * 不用 MP 分页插件、手写 SQL 的场景用这个工厂（Day22 评论列表）。
     *
     * <p>为什么需要：MP 的 {@code IPage} 会把 {@code COUNT(*)} 算在<b>全部</b>行上，
     * 而评论列表的分页对象是「根评论」—— {@code WHERE parent_id = 0 OR ...}
     * 一旦合成一条，total 就变成 3 根 + 97 回复 = 100，前端会显示 10 页却翻到空白。
     * 所以这里只能自己数根评论、自己算 offset。</p>
     *
     * <p>pages 用<b>向上取整</b>，且<b>至少为 1</b>：
     * {@code (total=0 + size=10 - 1) / 10 = 0}，而前端拿 {@code pages} 算
     * {@code v-for} 区间时，一页都渲染不出来 —— 看起来像接口挂了。
     * 统一「至少有 1 页」让前端不必为「0 条」单独写分支。</p>
     */
    public static <T> PageVO<T> of(List<T> records, long total, long page, long size) {
        int totalInt = toInt(total);
        int sizeInt = toInt(size);
        int pages = sizeInt <= 0 ? 0 : Math.max(1, (totalInt + sizeInt - 1) / sizeInt);
        return new PageVO<>(records, totalInt, toInt(page), sizeInt, pages);
    }

    /** 查询行（如 ContentBriefRow）与响应 VO 不同型时，由调用方完成映射后传入 */
    public static <T, R> PageVO<R> of(IPage<T> p, List<R> records) {
        return new PageVO<>(records, toInt(p.getTotal()), toInt(p.getCurrent()),
                toInt(p.getSize()), toInt(p.getPages()));
    }

    private static int toInt(long value) {
        return Math.toIntExact(value);
    }
}
