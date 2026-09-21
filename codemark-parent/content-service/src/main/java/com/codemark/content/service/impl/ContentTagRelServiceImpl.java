package com.codemark.content.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;
import com.codemark.content.entity.ContentTagRel;
import com.codemark.content.entity.Tag;
import com.codemark.content.mapper.ContentTagRelMapper;
import com.codemark.content.mapper.TagMapper;
import com.codemark.content.service.ContentTagRelService;
import com.codemark.content.util.TagBindingDiff;
import com.codemark.content.vo.ContentTagRow;
import com.codemark.content.vo.TagBriefVO;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 内容-标签关联服务实现。
 */
@Service
public class ContentTagRelServiceImpl extends ServiceImpl<ContentTagRelMapper, ContentTagRel>
        implements ContentTagRelService {

    private final TagMapper tagMapper;

    public ContentTagRelServiceImpl(TagMapper tagMapper) {
        this.tagMapper = tagMapper;
    }

    @Override
    public long countByTagId(Long tagId) {
        return lambdaQuery().eq(ContentTagRel::getTagId, tagId).count();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void bindTags(Long contentId, List<Long> tagIds) {
        Set<Long> target = new HashSet<>(tagIds);   // HashSet 顺带把 [1,1,2] 去重成 {1,2}
        requireTagsExist(target);

        Set<Long> existing = tagIdsOf(contentId);
        removeStale(contentId, TagBindingDiff.staleIds(existing, target));
        insertMissing(contentId, TagBindingDiff.missingIds(existing, target));
    }

    @Override
    public List<TagBriefVO> listTagsOfContent(Long contentId) {
        return baseMapper.selectTagRows(List.of(contentId)).stream()
                .map(TagBriefVO::from)
                .toList();
    }

    @Override
    public Map<Long, List<TagBriefVO>> mapTagsByContentIds(List<Long> contentIds) {
        // 一次查询取回全部，之后纯在内存分组 —— 无论列表多少条，关联查询永远只有这 1 次
        if (contentIds.isEmpty()) {
            return Collections.emptyMap();
        }
        return baseMapper.selectTagRows(contentIds).stream()
                .collect(Collectors.groupingBy(
                        ContentTagRow::getContentId,
                        // 这里必须用 lambda 而不是 TagBriefVO::from —— from 有重载，
                        // 方法引用在 groupingBy 的 downstream 里无法完成类型推断
                        Collectors.mapping(row -> TagBriefVO.from(row), Collectors.toList())));
    }

    private void removeStale(Long contentId, Set<Long> stale) {
        // 卫语句：空集合会让 MyBatis 生成 "IN ()"，那是 SQL 语法错误而不是"没有命中任何行"
        if (stale.isEmpty()) {
            return;
        }
        lambdaUpdate()
                .eq(ContentTagRel::getContentId, contentId)
                .in(ContentTagRel::getTagId, stale)
                .remove();
    }

    private void insertMissing(Long contentId, Set<Long> missing) {
        if (missing.isEmpty()) {
            return;
        }
        saveBatch(missing.stream().map(tagId -> rel(contentId, tagId)).toList());
    }

    private Set<Long> tagIdsOf(Long contentId) {
        return lambdaQuery()
                .select(ContentTagRel::getTagId)
                .eq(ContentTagRel::getContentId, contentId)
                .list().stream()
                .map(ContentTagRel::getTagId)
                .collect(Collectors.toSet());
    }

    /**
     * 校验传入的标签 ID 都真实存在。
     *
     * <p>用「查到的条数 ≠ 传入的条数」判断：比逐个 exists 少 N 次查询，
     * 也比先查出 List 再在内存比对省一次对象转换。</p>
     */
    private void requireTagsExist(Set<Long> tagIds) {
        if (tagIds.isEmpty()) {
            return;
        }
        long found = tagMapper.selectCount(new LambdaQueryWrapper<Tag>().in(Tag::getId, tagIds));
        if (found != tagIds.size()) {
            throw new BusinessException(ErrorCode.TAG_NOT_FOUND);
        }
    }

    private ContentTagRel rel(Long contentId, Long tagId) {
        ContentTagRel r = new ContentTagRel();
        r.setContentId(contentId);
        r.setTagId(tagId);
        return r;
    }
}
