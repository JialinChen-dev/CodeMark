package com.codemark.common.feign;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.io.Serializable;

/**
 * 用户内容统计的跨服务契约（api.md 1.6 的 {@code contentCount} / {@code likeCount} 数据源）。
 *
 * <p>统计口径：<b>只算 status=1 的已发布内容</b>。契约给了两条理由 ——
 * 把待审核算进去，点进主页会少几条（数字对不上）；
 * 而且「总数 - 可见数」的差值能反推「这人有几篇还在审核」，属于信息泄露。</p>
 *
 * <p>放在 common 而不是 content-service：user-service 要用它做 Feign 反序列化的目标类型，
 * 放在提供方会让消费方反过来依赖提供方模块。</p>
 */
@Data
@Schema(name = "ContentStatsVO", description = "用户已发布内容的聚合统计（跨服务契约）")
public class ContentStatsVO implements Serializable {

    private static final long serialVersionUID = 1L;

    @Schema(description = "用户ID（Long → JSON 字符串）")
    private Long userId;

    @Schema(description = "已发布内容数")
    private Integer contentCount;

    @Schema(description = "已发布内容获赞总数")
    private Integer likeCount;
}
