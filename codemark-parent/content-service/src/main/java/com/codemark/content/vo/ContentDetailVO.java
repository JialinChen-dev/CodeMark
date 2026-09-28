package com.codemark.content.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 内容详情（契约 api.md 2.3）：在 {@link ContentBriefVO} 基础上补大字段与视频元数据。
 *
 * <p>列表和详情是两个读模型 —— contentText 只在这里出现。</p>
 */
@Data
@Schema(name = "ContentDetailVO", description = "内容详情")
@EqualsAndHashCode(callSuper = true)
public class ContentDetailVO extends ContentBriefVO {

    @Schema(description = "图文正文 / 视频简介")
    private String contentText;

    @Schema(description = "视频元数据，仅 type=2 存在")
    private VideoMetaVO video;

    @Schema(description = "当前用户是否已点赞；未登录为 false（Day21 接 content_like 后替换）")
    private Boolean liked;

    @Schema(description = "是否已关注作者，MVP 恒 false（契约 2.3）")
    private Boolean authorFollowed;
}
