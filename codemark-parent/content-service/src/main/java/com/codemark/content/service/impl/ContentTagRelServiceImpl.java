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
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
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

    /**
     * 内容 → 标签列表的本地缓存（Day35-D）。
     *
     * <p>
     * 列表 / 搜索 / 主页每页都会补一次标签，是全链路里固定的第 3 次 DB 查询。
     * 标签是低频变更、读远多于写的数据，按 contentId 缓存 10 分钟，
     * 让同一批内容在缓存窗口内只回源一次。
     * </p>
     *
     * <p>
     * ⚠️ 没有标签的内容必须缓存空列表占位，否则"无标签"会被当成 miss，
     * 每轮都回源 —— 缓存等于白做（也挡不住对空结果的穿透）。
     * </p>
     */
    private final Cache<Long, List<TagBriefVO>> tagCache = Caffeine.newBuilder()
            .maximumSize(10_000)
            .expireAfterWrite(Duration.ofMinutes(10))
            .build();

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
        // 绑定完成后让该内容的标签缓存失效，下一次读回源重建
        tagCache.invalidate(contentId);
    }

    @Override
    public List<TagBriefVO> listTagsOfContent(Long contentId) {
        return baseMapper.selectTagRows(List.of(contentId)).stream()
                .map(TagBriefVO::from)
                .toList();
    }

    @Override
    public Map<Long, List<TagBriefVO>> mapTagsByContentIds(List<Long> contentIds) {
        if (contentIds.isEmpty()) {
            return Collections.emptyMap();
        }
        Set<Long> ids = new LinkedHashSet<>(contentIds);

        // 先看缓存，只对 miss 的那部分发一次 IN 查询 —— 批量语义不变，仍是 1 次（或 0 次）DB
        Map<Long, List<TagBriefVO>> cached = tagCache.getAllPresent(ids);
        List<Long> missing = ids.stream().filter(id -> !cached.containsKey(id)).toList();

        Map<Long, List<TagBriefVO>> result = new HashMap<>(cached);
        if (!missing.isEmpty()) {
            Map<Long, List<TagBriefVO>> loaded = baseMapper.selectTagRows(missing).stream()
                    .collect(Collectors.groupingBy(
                            ContentTagRow::getContentId,
                            // 这里必须用 lambda 而不是 TagBriefVO::from —— from 有重载，
                            // 方法引用在 groupingBy 的 downstream 里无法完成类型推断
                            Collectors.mapping(row -> TagBriefVO.from(row), Collectors.toList())));
            for (Long id : missing) {
                // 空列表占位：没有标签也是有效结果，不能让它每次都算 miss
                List<TagBriefVO> tags = loaded.getOrDefault(id, List.of());
                tagCache.put(id, tags);
                result.put(id, tags);
            }
        }
        return result;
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
