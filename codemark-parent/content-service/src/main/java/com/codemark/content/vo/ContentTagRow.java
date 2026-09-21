package com.codemark.content.vo;

import lombok.Data;

/**
 * 内容-标签联表查询的**行**映射对象，只在 Service 内部流转，不直接返回给前端。
 *
 * <p>为什么需要一个中间类型：{@code content_tag_rel} 只有 {@code content_id} 和 {@code tag_id}，
 * 但列表接口要的是标签名。联表查出来必然是「关联关系 + 标签信息」的混合行，
 * 而真正要返回前端的 {@link TagBriefVO} 是不含 {@code contentId} 的（那是纯关联字段，
 * 前端不需要知道）。所以先用这个类型接住查询结果，再按 contentId 分组、转成 TagBriefVO。</p>
 */
@Data
public class ContentTagRow {

    private Long contentId;

    private Long tagId;

    private String tagName;

    private Integer sort;
}
