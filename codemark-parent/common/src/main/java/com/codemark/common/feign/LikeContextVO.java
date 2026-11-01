package com.codemark.common.feign;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.io.Serializable;

/**
 * 点赞上下文（Day33）：首个点赞的门禁信息。
 *
 * <p>异步化以后不能再靠 {@code likeOnce()} 做门禁（那个调用会直接改计数），
 * 所以单独给一个只读入口：内容存在性与状态用 2001/2002 表达，
 * {@code likeCount} 供响应使用，{@code authorId} 供发通知使用。</p>
 */
@Data
@Schema(name = "LikeContextVO", description = "点赞门禁上下文：当前计数 + 内容作者")
public class LikeContextVO implements Serializable {

    private static final long serialVersionUID = 1L;

    @Schema(description = "读取时已知的点赞数")
    private Integer likeCount;

    /** 内容已被删除时为 null；调用方必须显式判空 */
    @Schema(description = "内容作者ID")
    private Long authorId;
}
