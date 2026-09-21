package com.codemark.content.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.codemark.content.dto.TagCreateDTO;
import com.codemark.content.dto.TagUpdateDTO;
import com.codemark.content.entity.Tag;
import com.codemark.content.vo.TagBriefVO;
import com.codemark.content.vo.TagVO;

import java.util.List;

/**
 * 标签服务。对应 api.md 2.8（列表）与 2.12（增删改）。
 */
public interface TagService extends IService<Tag> {

    /**
     * 新建标签。
     *
     * @throws com.codemark.common.exception.BusinessException 2003 同名标签已存在
     */
    TagBriefVO createTag(TagCreateDTO dto);

    /**
     * 修改标签名 / 排序。
     *
     * @throws com.codemark.common.exception.BusinessException 2008 标签不存在 ｜ 2003 改名后与他人重名
     */
    TagBriefVO updateTag(Long tagId, TagUpdateDTO dto);

    /**
     * 删除标签。
     *
     * <p>前置约束：标签下**仍有内容**时拒绝删除（2004），而不是级联删除关联数据。
     * 这样设计是因为删掉一个挂着几百条内容的标签会让这些内容失去分类，属于破坏性操作；
     * 且 api.md 2.12 已按此实现前端。</p>
     *
     * @throws com.codemark.common.exception.BusinessException 2008 标签不存在 ｜ 2004 标签下仍有内容
     */
    void deleteTag(Long tagId);

    /**
     * 标签列表，含每个标签下**已发布**内容数，按 sort 升序。不分页（标签总量小）。
     */
    List<TagVO> listTags();
}
