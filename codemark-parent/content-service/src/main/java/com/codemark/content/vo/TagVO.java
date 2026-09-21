package com.codemark.content.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 标签的完整形态，**仅** {@code GET /api/content/tags} 使用。
 *
 * <p>对应 api.md 2.1 的 {@code Tag}：在 {@code TagBriefVO} 基础上多一个 {@code contentCount}。</p>
 */
@Data
@EqualsAndHashCode(callSuper = true)
@Schema(name = "TagVO", description = "标签信息（含内容数）")
public class TagVO extends TagBriefVO {

    /**
     * 该标签下**已发布**内容数（content.status = 1）。
     *
     * <p>口径必须是已发布：这是公开接口，若把待审核内容也算进去，
     * 任何人都能用「标签总数 − 列表里能看到的数量」推算出待审核内容有多少条。</p>
     */
    @Schema(description = "该标签下已发布内容数")
    private Integer contentCount;
}
