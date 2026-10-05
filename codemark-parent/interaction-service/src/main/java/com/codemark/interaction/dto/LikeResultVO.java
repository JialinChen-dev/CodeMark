package com.codemark.interaction.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Getter;
import lombok.Setter;

/**
 * 点赞 / 取消点赞的响应体（契约 3.1）。
 *
 * <p>两个接口共用一个结构，前端一套解析。{@code likeCount} 是<b>服务端操作后的最新值</b>，
 * 不是「前端猜出来的 +1」—— 前端不用自己做乐观更新后再对齐，
 * 也就不会出现「点了两次变回未点赞」这类状态抖动。</p>
 */
@Getter
@Setter
@Schema(name = "LikeResult", description = "点赞操作结果")
public class LikeResultVO {

    @Schema(description = "操作后的状态：true 已点赞 / false 未点赞")
    private Boolean liked;

    @Schema(description = "操作后的最新总数")
    private Integer likeCount;

    public LikeResultVO(Boolean liked, Integer likeCount) {
        this.liked = liked;
        this.likeCount = likeCount;
    }
}