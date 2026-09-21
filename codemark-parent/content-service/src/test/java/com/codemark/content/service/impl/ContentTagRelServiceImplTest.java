package com.codemark.content.service.impl;

import com.codemark.common.exception.BusinessException;
import com.codemark.content.entity.ContentTagRel;
import com.codemark.content.entity.Tag;
import com.codemark.content.mapper.ContentTagRelMapper;
import com.codemark.content.mapper.TagMapper;
import com.codemark.content.support.MybatisPlusTestSupport;
import com.codemark.content.util.TagBindingDiff;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 内容-标签绑定的「差集增量」逻辑测试。
 *
 * <p>这是整个标签系统唯一有算法含量的地方：更新绑定关系时只删该删的、只插该插的，
 * 而不是全删全插。全删全插会扩大行锁范围、丢掉原有 created_at，并产生一批虚假的删除审计记录。</p>
 */
@ExtendWith(MockitoExtension.class)
class ContentTagRelServiceImplTest {

    @Mock
    private ContentTagRelMapper contentTagRelMapper;

    @Mock
    private TagMapper tagMapper;

    private ContentTagRelServiceImpl service;

    @BeforeAll
    static void initMybatisPlusMeta() {
        MybatisPlusTestSupport.initTableInfo(ContentTagRel.class, Tag.class);
    }

    @BeforeEach
    void injectBaseMapper() {
        service = new ContentTagRelServiceImpl(tagMapper);
        ReflectionTestUtils.setField(service, "baseMapper", contentTagRelMapper);
    }

    @Test
    @DisplayName("待删除 = 旧的里有、新的里没有")
    void computesStaleIds() {
        assertEquals(Set.of(1L), TagBindingDiff.staleIds(Set.of(1L, 2L, 3L), Set.of(2L, 3L, 4L)));
    }

    @Test
    @DisplayName("待新增 = 新的里有、旧的里没有")
    void computesMissingIds() {
        assertEquals(Set.of(4L), TagBindingDiff.missingIds(Set.of(1L, 2L, 3L), Set.of(2L, 3L, 4L)));
    }

    @Test
    @DisplayName("顺序变化不算变化 —— 前端把 [1,2] 传成 [2,1] 不应产生任何写操作")
    void orderChangeIsNotAChange() {
        assertTrue(TagBindingDiff.staleIds(Set.of(1L, 2L), Set.of(2L, 1L)).isEmpty());
        assertTrue(TagBindingDiff.missingIds(Set.of(1L, 2L), Set.of(2L, 1L)).isEmpty());
    }

    @Test
    @DisplayName("全部解绑时，待删除是完整的旧集合，待新增为空")
    void computesFullRemoval() {
        assertEquals(Set.of(1L, 2L), TagBindingDiff.staleIds(Set.of(1L, 2L), Set.of()));
        assertEquals(Set.of(), TagBindingDiff.missingIds(Set.of(1L, 2L), Set.of()));
    }

    @Test
    @DisplayName("卫语句：绑定关系没变化时，delete 和 insert 一次都不能发")
    void skipsWriteWhenNothingChanged() {
        // 现有绑定是 [1,2]，新的也是 [1,2]
        when(contentTagRelMapper.selectList(any()))
                .thenReturn(List.of(rel(10L, 1L), rel(10L, 2L)));
        // 两个标签都真实存在
        when(tagMapper.selectCount(any())).thenReturn(2L);

        service.bindTags(10L, List.of(1L, 2L));

        // 空集合会让 MyBatis 生成 "IN ()"，那是 SQL 语法错误，所以必须靠卫语句拦在前面
        verify(contentTagRelMapper, never()).delete(any());
        verify(contentTagRelMapper, never()).insert(any());
    }

    @Test
    @DisplayName("传入了不存在的标签 ID：抛 2008，且不产生任何写操作")
    void rejectsUnknownTagId() {
        // 传 3 个 id，但数据库里只找到 2 个 —— 说明有一个不存在
        when(tagMapper.selectCount(any())).thenReturn(2L);

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.bindTags(10L, List.of(1L, 2L, 99L)));
        assertEquals(2008, e.getCode());

        verify(contentTagRelMapper, never()).delete(any());
        verify(contentTagRelMapper, never()).selectList(any());
    }

    private ContentTagRel rel(Long contentId, Long tagId) {
        ContentTagRel r = new ContentTagRel();
        r.setContentId(contentId);
        r.setTagId(tagId);
        return r;
    }
}
