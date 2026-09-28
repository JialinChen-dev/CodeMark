package com.codemark.content.vo;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 列表查询的投影行（Day13 决策 1：列表和详情是两个读模型）。
 *
 * <p>content_text 上限 20000 字符，列表页渲染卡片永远用不到 ——
 * InnoDB 大字段存溢出页，拖出来是额外随机 IO，50 条就是 1MB 纯无用流量。
 * 这个 VO <b>根本没有 contentText 字段</b>：查了不用 = 带宽和 IO 已经花了，
 * 只是没体现在页面上；让「查不到」比「不用」更省。投影列在
 * {@code ContentMapper.xml} 里写死，禁止 select *。</p>
 */
@Data
public class ContentBriefRow {

    private Long id;

    private Long userId;

    private String title;

    private Integer type;

    private String coverUrl;

    private Integer status;

    private Integer viewCount;

    private Integer likeCount;

    private Integer commentCount;

    private LocalDateTime createdAt;
}
