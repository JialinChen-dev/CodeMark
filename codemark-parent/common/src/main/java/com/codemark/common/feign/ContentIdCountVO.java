package com.codemark.common.feign;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.io.Serializable;

/**
 * 「内容 id + 计数」的批量真值行（Day33 对账用）。
 *
 * <p>用 List 而不是 Map：Map 的 key 会被 JSON 字符串化，
 * 19 位 id 在调用方还原成 Long 时容易出类型歧义。List 里显式带 id，不会错。</p>
 */
@Data
@Schema(name = "ContentIdCountVO", description = "内容ID与计数")
public class ContentIdCountVO implements Serializable {

    private static final long serialVersionUID = 1L;

    @Schema(description = "内容ID")
    private Long contentId;

    @Schema(description = "计数")
    private Integer count;
}
