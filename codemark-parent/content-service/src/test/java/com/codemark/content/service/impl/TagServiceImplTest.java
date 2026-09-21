package com.codemark.content.service.impl;

import com.codemark.common.exception.BusinessException;
import com.codemark.content.dto.TagCreateDTO;
import com.codemark.content.entity.Tag;
import com.codemark.content.mapper.TagMapper;
import com.codemark.content.service.ContentTagRelService;
import com.codemark.content.support.MybatisPlusTestSupport;
import com.codemark.content.vo.TagBriefVO;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 标签创建与删除的业务逻辑测试。
 *
 * <p>不启 Spring 容器、不连数据库：Service 里的判断是纯逻辑，用 mock 的 mapper 就能验证，
 * 这样的测试跑得快、也不依赖 test 环境配置。</p>
 */
@ExtendWith(MockitoExtension.class)
class TagServiceImplTest {

    @Mock
    private TagMapper tagMapper;

    @Mock
    private ContentTagRelService contentTagRelService;

    @InjectMocks
    private TagServiceImpl tagService;

    @BeforeAll
    static void initMybatisPlusMeta() {
        MybatisPlusTestSupport.initTableInfo(Tag.class);
    }

    @BeforeEach
    void injectBaseMapper() {
        // ServiceImpl 的 baseMapper 是继承来的 protected 字段，Mockito 的构造器注入覆盖不到，显式塞进去
        ReflectionTestUtils.setField(tagService, "baseMapper", tagMapper);
    }

    @Test
    @DisplayName("创建成功：名称被规范化、sort 缺省补 0、返回带自增 id 的 VO")
    void createsTagWithNormalizedName() {
        // 不存在同名标签
        when(tagMapper.selectCount(any())).thenReturn(0L);
        // insert 时模拟 MyBatis-Plus 回填雪花 id
        doAnswer(invocation -> {
            invocation.<Tag>getArgument(0).setId(1001L);
            return 1;
        }).when(tagMapper).insert(any(Tag.class));

        TagCreateDTO dto = new TagCreateDTO();
        dto.setTagName("  Java  ");

        TagBriefVO vo = tagService.createTag(dto);

        assertEquals("Java", vo.getTagName());
        assertEquals(0, vo.getSort());
        assertEquals(1001L, vo.getId());
    }

    @Test
    @DisplayName("同名标签已存在：抛 2003，且根本不会走到 insert")
    void rejectsDuplicateNameBeforeInsert() {
        when(tagMapper.selectCount(any())).thenReturn(1L);

        TagCreateDTO dto = new TagCreateDTO();
        dto.setTagName("Java");

        BusinessException e = assertThrows(BusinessException.class, () -> tagService.createTag(dto));
        assertEquals(2003, e.getCode());
        verify(tagMapper, never()).insert(any());
    }

    @Test
    @DisplayName("并发兜底：先查通过但 insert 撞上唯一索引，DuplicateKeyException 必须翻译成 2003")
    void translatesDuplicateKeyException() {
        // 模拟并发窗口：两个请求都查到"不存在"
        when(tagMapper.selectCount(any())).thenReturn(0L);
        when(tagMapper.insert(any(Tag.class))).thenThrow(new DuplicateKeyException("tag_name"));

        TagCreateDTO dto = new TagCreateDTO();
        dto.setTagName("Java");

        BusinessException e = assertThrows(BusinessException.class, () -> tagService.createTag(dto));
        assertEquals(2003, e.getCode());
    }

    @Test
    @DisplayName("删除：标签下还有内容时拒绝，抛 2004")
    void rejectsDeletingTagWithContent() {
        when(tagMapper.selectById(1L)).thenReturn(tag(1L, "Java"));
        when(contentTagRelService.countByTagId(1L)).thenReturn(3L);

        BusinessException e = assertThrows(BusinessException.class, () -> tagService.deleteTag(1L));
        assertEquals(2004, e.getCode());
        verify(tagMapper, never()).deleteById(anyLong());
    }

    @Test
    @DisplayName("删除：标签下无内容时允许物理删除")
    void deletesTagWithoutContent() {
        when(tagMapper.selectById(2L)).thenReturn(tag(2L, "Go"));
        when(contentTagRelService.countByTagId(2L)).thenReturn(0L);

        tagService.deleteTag(2L);

        verify(tagMapper).deleteById(2L);
    }

    @Test
    @DisplayName("删除不存在的标签：抛 2008")
    void rejectsDeletingMissingTag() {
        when(tagMapper.selectById(999L)).thenReturn(null);

        BusinessException e = assertThrows(BusinessException.class, () -> tagService.deleteTag(999L));
        assertEquals(2008, e.getCode());
    }

    private Tag tag(Long id, String name) {
        Tag t = new Tag();
        t.setId(id);
        t.setTagName(name);
        return t;
    }
}
