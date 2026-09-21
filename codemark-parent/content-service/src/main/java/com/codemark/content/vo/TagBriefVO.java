package com.codemark.content.vo;

import com.codemark.content.entity.Tag;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * 标签的「嵌入形态」：出现在内容对象里的标签，以及创建/修改标签的返回值。
 *
 * <p>对应 api.md 2.1 的 {@code TagBrief}：只含 {@code id} / {@code tagName} / {@code sort}。
 * 之所以不带 {@code contentCount}，是因为那是「该标签下一共有多少内容」的**全局**语义，
 * 属于标签列表接口；塞进单条内容里既冗余（同一标签在 100 条内容里重复 100 次），
 * 又会让读者误以为是「这条内容里该标签出现几次」。</p>
 */
@Data
@Schema(name = "TagBriefVO", description = "标签简要信息")
public class TagBriefVO {

    @Schema(description = "标签ID")
    private Long id;

    @Schema(description = "标签名称")
    private String tagName;

    @Schema(description = "排序权重")
    private Integer sort;

    public static TagBriefVO from(Tag tag) {
        TagBriefVO vo = new TagBriefVO();
        vo.setId(tag.getId());
        vo.setTagName(tag.getTagName());
        vo.setSort(tag.getSort());
        return vo;
    }

    /** 从联表查询的行转换 —— 这里刻意丢弃 contentId，那是分组用的关联字段，不属于标签自身 */
    public static TagBriefVO from(ContentTagRow row) {
        TagBriefVO vo = new TagBriefVO();
        vo.setId(row.getTagId());
        vo.setTagName(row.getTagName());
        vo.setSort(row.getSort());
        return vo;
    }
}
