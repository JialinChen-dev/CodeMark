package com.codemark.content.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;
import com.codemark.content.dto.TagCreateDTO;
import com.codemark.content.dto.TagUpdateDTO;
import com.codemark.content.entity.Tag;
import com.codemark.content.mapper.TagMapper;
import com.codemark.content.service.ContentTagRelService;
import com.codemark.content.service.TagService;
import com.codemark.content.util.TagNames;
import com.codemark.content.vo.TagBriefVO;
import com.codemark.content.vo.TagVO;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 标签服务实现。
 *
 * <h3>唯一性的处理方式（本项目最重要的一条约定）</h3>
 * 应用层「先查」只是**快速失败**，用来在非并发场景给出友好提示；
 * 真正的正确性由**数据库唯一索引**保证 —— 并发窗口里后来者会撞上索引，
 * 这里捕获 {@code DuplicateKeyException} 翻译成 2003。
 *
 * <p>不用锁：{@code synchronized} 是 JVM 级，多实例部署即失效；
 * 分布式锁对「管理员建标签」这种低频操作属于过度设计。</p>
 */
@Service
public class TagServiceImpl extends ServiceImpl<TagMapper, Tag> implements TagService {

    private final ContentTagRelService contentTagRelService;

    public TagServiceImpl(ContentTagRelService contentTagRelService) {
        this.contentTagRelService = contentTagRelService;
    }

    @Override
    public TagBriefVO createTag(TagCreateDTO dto) {
        String name = TagNames.normalize(dto.getTagName());
        requireNameAbsent(name, null);
        Tag saved = insertOrConflict(entity(null, name, dto.getSort()));
        return TagBriefVO.from(saved);
    }

    @Override
    public TagBriefVO updateTag(Long tagId, TagUpdateDTO dto) {
        Tag tag = requireTag(tagId);
        String name = TagNames.normalize(dto.getTagName());
        // 改名时要把自己排除在查重之外，否则「没改名直接保存」会把自己判成重名
        requireNameAbsent(name, tagId);

        tag.setTagName(name);
        tag.setSort(dto.getSort() == null ? 0 : dto.getSort());
        updateOrConflict(tag);
        return TagBriefVO.from(tag);
    }

    @Override
    public void deleteTag(Long tagId) {
        requireTag(tagId);
        requireNoContent(tagId);
        removeById(tagId);
    }

    @Override
    public List<TagVO> listTags() {
        return baseMapper.selectTagList();
    }

    /**
     * 查重。{@code excludeTagId} 非空时把自己排除（改名场景）。
     */
    private void requireNameAbsent(String name, Long excludeTagId) {
        boolean duplicated = lambdaQuery()
                .eq(Tag::getTagName, name)
                .ne(excludeTagId != null, Tag::getId, excludeTagId)
                .count() > 0;
        if (duplicated) {
            throw new BusinessException(ErrorCode.TAG_DUPLICATE);
        }
    }

    private Tag insertOrConflict(Tag tag) {
        try {
            save(tag);
        } catch (DuplicateKeyException e) {
            // 并发窗口：两个请求都通过了 requireNameAbsent，由唯一索引裁决胜负
            throw new BusinessException(ErrorCode.TAG_DUPLICATE);
        }
        return tag;
    }

    private void updateOrConflict(Tag tag) {
        try {
            updateById(tag);
        } catch (DuplicateKeyException e) {
            throw new BusinessException(ErrorCode.TAG_DUPLICATE);
        }
    }

    private Tag requireTag(Long tagId) {
        Tag tag = getById(tagId);
        if (tag == null) {
            throw new BusinessException(ErrorCode.TAG_NOT_FOUND);
        }
        return tag;
    }

    private void requireNoContent(Long tagId) {
        if (contentTagRelService.countByTagId(tagId) > 0) {
            throw new BusinessException(ErrorCode.TAG_HAS_CONTENT);
        }
    }

    private Tag entity(Long id, String name, Integer sort) {
        Tag tag = new Tag();
        tag.setId(id);
        tag.setTagName(name);
        tag.setSort(sort == null ? 0 : sort);
        return tag;
    }
}
