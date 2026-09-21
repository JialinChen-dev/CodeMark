package com.codemark.content.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.codemark.content.entity.ContentTagRel;
import com.codemark.content.vo.TagBriefVO;

import java.util.List;
import java.util.Map;

/**
 * 内容-标签关联服务。
 */
public interface ContentTagRelService extends IService<ContentTagRel> {

    /**
     * 该标签被多少条内容引用（供删除标签前的 2004 校验用）。
     */
    long countByTagId(Long tagId);

    /**
     * 把某条内容的标签**设置为** {@code tagIds}。
     *
     * <p>语义是「设置为」而不是「追加」，因此天然幂等：发布时调用（无旧绑定，等于全量插入）
     * 和编辑时调用（算差集，只删该删的、只插该插的）走的是同一段代码。</p>
     *
     * @throws com.codemark.common.exception.BusinessException 2008 传入了不存在的标签 ID
     */
    void bindTags(Long contentId, List<Long> tagIds);

    /**
     * 查询一条内容上的标签列表。
     */
    List<TagBriefVO> listTagsOfContent(Long contentId);

    /**
     * 批量查询多条内容的标签，返回 {@code contentId -> 标签列表}。
     */
    Map<Long, List<TagBriefVO>> mapTagsByContentIds(List<Long> contentIds);
}
