package com.codemark.common.feign;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.io.Serializable;

/**
 * 点赞一次的结果（跨服务契约）：最新计数 + 内容作者。
 *
 * <p>合成一个响应而不是分两次调用：计数本来就要回读，作者是发通知的必需项，
 * 合在一起能让点赞这条热路径少一次跨服务往返。</p>
 */
@Data
@Schema(name = "ContentLikeOutcomeVO", description = "点赞结果：最新计数 + 内容作者")
public class ContentLikeOutcomeVO implements Serializable {

    private static final long serialVersionUID = 1L;

    @Schema(description = "点赞后的最新计数")
    private Integer likeCount;

    /** 内容已被删除时为 null；调用方必须显式判空，不能当成「作者是 0」 */
    @Schema(description = "内容作者ID")
    private Long authorId;
}
