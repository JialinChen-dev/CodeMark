package com.codemark.content.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 内容卡片（契约 api.md 2.1 的 {@code ContentBrief}），在列表/搜索/个人主页/后台审核复用。
 *
 * <p>author/tags 内联进卡片而非让前端按 id 二次请求 —— 列表 N 条，
 * 逐个补数据就是 N+1 请求，后端一次组装好（契约 2.1 前瞻设计）。
 * tags 用 {@link TagBriefVO}（无 contentCount）：那是「标签下共有多少内容」的
 * 全局统计，属于标签列表接口，塞进每条内容既冗余又语义含糊。</p>
 */
@Data
@Schema(name = "ContentBriefVO", description = "内容卡片")
public class ContentBriefVO {

    @Schema(description = "内容ID（Long → JSON 字符串）")
    private Long id;

    @Schema(description = "标题")
    private String title;

    @Schema(description = "类型：1 图文 2 视频")
    private Integer type;

    @Schema(description = "封面图地址，图文为 null")
    private String coverUrl;

    @Schema(description = "状态：0 待审核 1 已发布 2 已下架")
    private Integer status;

    @Schema(description = "浏览量")
    private Integer viewCount;

    @Schema(description = "点赞数")
    private Integer likeCount;

    @Schema(description = "评论数")
    private Integer commentCount;

    @Schema(description = "作者")
    private AuthorBriefVO author;

    @Schema(description = "标签列表")
    private List<TagBriefVO> tags;

    @Schema(description = "创建时间（ISO-8601 字符串）")
    private LocalDateTime createdAt;
}
